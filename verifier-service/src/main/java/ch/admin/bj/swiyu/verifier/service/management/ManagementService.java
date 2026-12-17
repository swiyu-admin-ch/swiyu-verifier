package ch.admin.bj.swiyu.verifier.service.management;

import ch.admin.bj.swiyu.tsverifier.statement.VerificationQueryPublicStatement;
import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationErrorResponseCode;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationException;
import ch.admin.bj.swiyu.verifier.domain.VerificationResultData;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.domain.management.ResponseModeType;
import ch.admin.bj.swiyu.verifier.domain.management.ResponseSpecification;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlQuery;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationRejectionDto;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationResponseDto;
import ch.admin.bj.swiyu.verifier.dto.management.ConfigurationOverrideDto;
import ch.admin.bj.swiyu.verifier.dto.management.CreateVerificationManagementDto;
import ch.admin.bj.swiyu.verifier.dto.management.ManagementResponseDto;
import ch.admin.bj.swiyu.verifier.dto.management.ResponseModeTypeDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlQueryDto;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementCacheService;
import ch.admin.bj.swiyu.verifier.service.trust.ValidatedPublicStatement;
import ch.admin.bj.swiyu.verifier.service.vqps.VqpsRegistrationService;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import jakarta.annotation.Nullable;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static ch.admin.bj.swiyu.verifier.common.exception.VerificationException.submissionError;
import static ch.admin.bj.swiyu.verifier.service.management.ManagementMapper.toManagementResponseDto;
import static ch.admin.bj.swiyu.verifier.service.management.ManagementMapper.uriToVerificationPresentation;

/**
 * Service responsible for verification management lifecycle operations.
 *
 * <p>Orchestrates creation, retrieval, and state transitions of {@link Management} entities.
 * On creation, optionally registers a vqPS from {@code verification_purpose} or resolves a
 * pre-published vqPS referenced by {@code vqps_jti}.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ManagementService {

    private final ApplicationProperties applicationProperties;
    private final ManagementTransactionalService managementTransactionalService;

    /**
     * Optional vqPS registration service, active only when TMS Authoring URL is configured.
     */
    private final Optional<VqpsRegistrationService> vqpsRegistrationService;

    /**
     * Optional Trust Registry access for resolving pre-published vqPS statements.
     */
    private final Optional<TrustStatementCacheService> trustStatementCacheService;

    /**
     * Retrieves an active management entity by its ID.
     *
     * @param requestId the UUID of the management entity
     * @return the Management entity
     * @throws VerificationException         if the entity is not found
     * @throws ProcessClosedException        if the entity is expired
     */
    public Management getActiveManagementById(UUID requestId) {
        var management = managementTransactionalService.findById(requestId)
                .orElseThrow(() -> submissionError(VerificationErrorResponseCode.AUTHORIZATION_REQUEST_OBJECT_NOT_FOUND,
                        "Management entity not found: " + requestId));

        if (management.isExpired()) {
            log.info("Management entity for id {} is expired", requestId);
            throw new ProcessClosedException();
        }

        return management;
    }

    /**
     * Retrieves and returns a management response DTO by ID, handling expiration
     *
     * @param id the UUID of the management entity
     * @param responseCode the expected response code for redirect-enabled sessions (optional)
     * @return the mapped {@link ManagementResponseDto}
     */
    public ManagementResponseDto getManagementResponseDto(UUID id, UUID responseCode) {
        log.debug("requested verification for id: {}", id);
        var management = managementTransactionalService.findAndHandleExpiration(id, responseCode);
        return toManagementResponseDto(management, applicationProperties);
    }

    /**
     * Creates a new verification management based on the provided request.
     *
     * <p>If {@code verification_purpose} is present and the vqPS authoring service is active,
     * the DCQL query is registered at the TMS. Alternatively, {@code vqps_jti} resolves an
     * already-published statement through the Trust Registry. The reference is stored on the
     * Management entity for injection into the Authorization Request.</p>
     *
     * @param request the DTO containing creation details
     * @return the ManagementResponseDto for the created management
     */
    public ManagementResponseDto createVerificationManagement(CreateVerificationManagementDto request) {
        CreateVerificationManagementValidator.validate(request);

        DcqlQuery dcqlQuery = DcqlMapper.toDcqlQuery(request.dcqlQuery());
        dcqlQuery.addTrustedAuthorityDids(request.acceptedIssuerDids());
        ResponseSpecification responseSpecification = createResponseSpecificationBuilder(request.responseMode()).build();

        String vqpsQueryHash = null;
        UUID vqpsJti = request.vqpsJti();
        if (request.verificationPurpose() != null && vqpsRegistrationService.isPresent()) {
            var purpose = request.verificationPurpose();
            long verificationExpiresAt = Instant.now().getEpochSecond() + applicationProperties.getVerificationTTL();
            String verifierDid = resolveVerifierDid(request.configuration_override());
            vqpsQueryHash = vqpsRegistrationService.get().getOrRegisterVqps(purpose, request.dcqlQuery(), verificationExpiresAt, verifierDid);
            log.debug("vqPS registered/cached for scope={}", purpose.scope());
        }
        if (vqpsJti != null) {
            TrustStatementCacheService statementCache = trustStatementCacheService.orElseThrow(() ->
                    new IllegalStateException("Trust Registry API must be configured to use vqps_jti"));
            String verifierDid = resolveVerifierDid(request.configuration_override());
            Instant requiredValidUntil = Instant.now().plusSeconds(applicationProperties.getVerificationTTL());
            ValidatedPublicStatement statement = statementCache.getVerificationQueryPublicStatement(vqpsJti, verifierDid, requiredValidUntil)
                    .orElseThrow(() -> new IllegalArgumentException("No valid published vqPS found for JTI " + vqpsJti));
            VerificationQueryPublicStatement parsedStatement = statement.getParsedStatement().orElseThrow();
            Map<String, Object> publishedDcqlQuery = parsedStatement.getRequest().getQuery();
            if (!isSameDcqlQuery(publishedDcqlQuery, request.dcqlQuery())) {
                throw new IllegalArgumentException("The published vqPS DCQL query does not match dcql_query");
            }
            log.debug("Using pre-published vqPS for scope={}", parsedStatement.getRequest().getScope());
        }

        Management management = managementTransactionalService.saveNewManagement(
                dcqlQuery,
                request,
                responseSpecification,
                vqpsQueryHash,
                vqpsJti,
                request.redirectURI()
        );
        log.debug("Created pending verification for id: {}", management.getId());
        return toManagementResponseDto(management, applicationProperties);
    }

    /**
     * Compares the published and requested DCQL queries after parsing both from JSON with the same
     * mapper. Comparing the raw structures fails for numbers (e.g. array indices in claim paths),
     * since the vqPS claims are parsed by Nimbus as {@code Long} while Jackson binds {@code Integer}.
     */
    private static boolean isSameDcqlQuery(Object publishedDcqlQuery, DcqlQueryDto requestedDcqlQuery) {
        try {
            return Objects.equals(toNormalizedDcqlQuery(publishedDcqlQuery), toNormalizedDcqlQuery(requestedDcqlQuery));
        } catch (JacksonException e) {
            log.info("Published vqPS DCQL query cannot be mapped to a DCQL query: {}", e.getMessage());
            return false;
        }
    }

    private static DcqlQueryDto toNormalizedDcqlQuery(Object dcqlQuery) {
        var mapper = ManagementMapper.OBJECT_MAPPER;
        return mapper.readValue(mapper.writeValueAsString(dcqlQuery), DcqlQueryDto.class);
    }


    private ResponseSpecification.ResponseSpecificationBuilder createResponseSpecificationBuilder(ResponseModeTypeDto responseMode) {
        var responseModeType = responseMode == null ? ResponseModeType.DIRECT_POST : ManagementMapper.toResponseMode(responseMode);
        var responseSpecificationBuilder = ResponseSpecification.builder().responseModeType(responseModeType);
        if (ResponseModeTypeDto.DIRECT_POST_JWT.equals(responseMode)) {
            createEncryptionKeys(responseSpecificationBuilder);
        }
        return responseSpecificationBuilder;
    }

    /**
     * Resolves the effective verifier DID to be used for the {@code sub} claim of a vqPS submission.
     *
     * <p>Returns the {@code configuration_override.verifier_did} if present, otherwise falls back to
     * the statically configured {@code application.client-id}. No client-id prefix is applied, to stay
     * consistent with the previous behaviour where the raw DID (without prefix) was used as {@code sub}.</p>
     *
     * @param configurationOverride the optional per-request configuration override, may be {@code null}
     * @return the effective verifier DID, without any client-id prefix
     */
    private String resolveVerifierDid(@Nullable ConfigurationOverrideDto configurationOverride) {
        var override = ManagementMapper.toSigningOverride(configurationOverride);
        return override == null
                ? applicationProperties.getClientId()
                : override.verifierDidOrDefault(applicationProperties.getClientId());
    }

    private static void createEncryptionKeys(ResponseSpecification.ResponseSpecificationBuilder responseSpecificationBuilder) {
        try {
            var ephemeralEncryptionKey = new ECKeyGenerator(Curve.P_256)
                    .keyID(UUID.randomUUID().toString())
                    .algorithm(JWEAlgorithm.ECDH_ES)
                    .generate();
            JWKSet jwkSet = new JWKSet(ephemeralEncryptionKey);

            // Public keys used in request object
            responseSpecificationBuilder.jwks(jwkSet.toString(true));
            responseSpecificationBuilder.encryptedResponseEncValuesSupported(List.of("A256GCM"));
            // Private Keys used to unpack Encryption
            responseSpecificationBuilder.jwksPrivate(jwkSet.toString(false));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Removes all expired managements from the system.
     */
    public void removeExpiredManagements() {
        managementTransactionalService.deleteExpiredManagements();
    }

    /**
     * Loads a management entity for update operations.
     *
     * @param managementEntityId the UUID of the management entity
     * @return the Management entity
     */
    public Management claimSessionForProcessing(UUID managementEntityId) {
        return managementTransactionalService.claimSessionForProcessing(managementEntityId);
    }

    /**
     * Marks the verification as succeeded with the provided data.
     *
     * @param managementEntityId    the UUID of the management entity
     * @param verificationResultData the data from the credential subject
     * @return the {@link VerificationPresentationResponseDto} containing the response URI
     */
    public VerificationPresentationResponseDto markVerificationDone(UUID managementEntityId, VerificationResultData verificationResultData) {
        var uri = managementTransactionalService.markVerificationDone(managementEntityId, verificationResultData);
        return uriToVerificationPresentation(uri);
    }

    /**
     * Marks the verification as failed with the provided exception.
     *
     * @param managementEntityId the UUID of the management entity
     * @param e                  the VerificationException containing error details
     */
    public void markVerificationFailed(UUID managementEntityId, VerificationException e) {
        managementTransactionalService.markVerificationException(managementEntityId, e);
    }

    /**
     * Marks the verification as failed due to client rejection.
     *
     * @param managementEntityId the UUID of the management entity
     * @param rejection          the error response from the wallet
     * @return the {@link VerificationPresentationResponseDto} without a redirect uri
     */
    public VerificationPresentationResponseDto markVerificationFailedDueToClientRejection(UUID managementEntityId, VerificationPresentationRejectionDto rejection) {
        managementTransactionalService.markVerificationRejected(managementEntityId, rejection);
        return uriToVerificationPresentation(null);
    }
}