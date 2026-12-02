package ch.admin.bj.swiyu.verifier.service.trust;

import ch.admin.bj.swiyu.jwtvalidator.JwtValidatorException;
import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.domain.vqps.VqpsRepository;
import ch.admin.bj.swiyu.verifier.dto.requestobject.RequestObjectDto;
import ch.admin.bj.swiyu.verifier.dto.requestobject.VerifierInfoEntryDto;
import com.nimbusds.jwt.JWTParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

import java.text.ParseException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Injects Trust Protocol 2.0 trust statements into the JWT-Secured Authorization Request.
 * <p>
 * Assembles the {@code verifier_info} array by combining:
 * <ul>
 *   <li>{@code idTS} – Identity Trust Statement (fetched from TMS and cached in-memory)</li>
 *   <li>{@code pvaTS} – Protected Verification Authorization Trust Statements (cached in-memory as a list)</li>
 *   <li>{@code vqPS} – the statement referenced by a management record's JTI or local query hash</li>
 * </ul>
 * <p>
 * Thread safety is guaranteed by the builder pattern: a fresh {@link RequestObjectDto} is created
 * per call via {@code toBuilder().build()} – no shared mutable state is mutated.
 * <p>
 * Conditionally active: if {@code swiyu.trust-registry.api-url} is absent, no trust statements are
 * injected. A management explicitly referencing a published vqPS is rejected if the integration
 * is unavailable, rather than silently sending a request without that statement.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnBean(TrustStatementCacheService.class)
public class TrustStatementInjectionService {

    private final ApplicationProperties applicationProperties;
    private final TrustStatementCacheService trustStatementCacheService;

    /**
     * Validator for signature verification at inject time.
     * Each cached trust statement JWT is verified against the Trust Registry's current
     * DID Document before injection. This ensures key rotations are detected immediately,
     * without waiting for cache expiry. On failure the cache entry is invalidated so a
     * fresh statement is fetched next time.
     */
    private final TrustStatementValidator trustStatementValidator;

    /**
     * Optional repository for persisted vqPS cache entries.
     * When present and the management entity carries a vqPS scope, the corresponding
     * vqPS JWT is injected into the {@code verifier_info} array.
     */
    private final Optional<VqpsRepository> vqpsCacheRepository;

    /**
     * Returns a new {@link RequestObjectDto} with the {@code verifier_info} array populated from
     * active trust statements. Unavailable idTS and pvaTS statements are skipped for graceful
     * degradation; an explicitly referenced vqPS must resolve successfully or request creation fails.
     *
     * @param requestObject the base request object to enrich
     * @param verifierDid   the verifier DID under which idTS / pvaTS are looked up in the
     *                      trust-registry cache (already resolved by the caller, taking any
     *                      per-management override into account)
     * @return a new {@link RequestObjectDto} instance with the {@code verifier_info} array set
     */
    public RequestObjectDto injectVerifierInfo(RequestObjectDto requestObject, String verifierDid, Management managementEntity) {
        List<VerifierInfoEntryDto> verifierInfo = new ArrayList<>();

        var override = managementEntity.getConfigurationOverride();
        var clientId = override.verifierDidOrDefault(applicationProperties.getClientId());

        injectIdentityTrustStatement(verifierInfo, clientId);
        injectProtectedVerificationAuthorizationTrustStatements(verifierInfo, clientId);
        Optional<String> vqpsScope = injectVqPs(verifierInfo, managementEntity);

        if (verifierInfo.isEmpty()) {
            log.warn("No TP2.0 trust statements available – returning request object without verifier_info");
            return requestObject;
        }

        log.debug("Injecting TP2.0 verifier_info for verifier {}: {} statement(s)", verifierDid, verifierInfo.size());

        var builder = requestObject.toBuilder().verifierInfo(verifierInfo);

        // Per OID4VP spec: when a vqPS is present, the Authorization Request MUST use
        // the scope parameter instead of dcql_query (they are mutually exclusive).
        vqpsScope.ifPresent(scope -> {
            builder.scope(scope);
            builder.dcqlQuery(null);
            log.debug("vqPS present – replacing dcql_query with scope={}", scope);
        });

        return builder.build();
    }

    /**
     * Fetches the idTS JWT, verifies its signature, and adds it to the verifier_info list.
     * On signature failure the cache is invalidated.
     *
     * @param verifierInfo the list to append to
     * @param issuerDid    the verifier DID to look up in the trust registry
     */
    private void injectIdentityTrustStatement(List<VerifierInfoEntryDto> verifierInfo, String issuerDid) {
        String idTs = trustStatementCacheService.getIdentityTrustStatement(issuerDid);
        if (idTs == null) {
            log.debug("No idTS available for DID {} – skipping injection", issuerDid);
            return;
        }
        if (!verifySignatureOrInvalidate(idTs, "idTS", issuerDid)) {
            return;
        }
        verifierInfo.add(VerifierInfoEntryDto.ofJwt(idTs));
    }

    /**
     * Fetches all cached {@code pvaTS} JWTs and appends every entry that passes signature
     * verification to {@code verifier_info}.
     *
     * <p>No filtering against the session's DCQL query is performed: the pvaTS authorizes
     * the verifier as a whole; wallets compare requested fields against the pvaTS
     * {@code authorized_fields} on their side. Injecting all valid pvaTS does not grant the
     * verifier any extra authority.</p>
     *
     * @param verifierInfo the list to append to
     * @param verifierDid  the verifier DID whose pvaTS statements are cached
     */
    private void injectProtectedVerificationAuthorizationTrustStatements(
            List<VerifierInfoEntryDto> verifierInfo, String verifierDid) {

        List<String> allPvaTs = trustStatementCacheService.getProtectedVerificationAuthorizationTrustStatements(verifierDid);
        if (allPvaTs.isEmpty()) {
            log.debug("No pvaTS available for verifier {} – skipping injection", verifierDid);
            return;
        }

        for (String pvaTsJwt : allPvaTs) {
            if (verifySignatureOrInvalidate(pvaTsJwt, "pvaTS", verifierDid)) {
                verifierInfo.add(VerifierInfoEntryDto.ofJwt(pvaTsJwt));
            }
        }
    }

    /**
     * Resolves the vqPS referenced by the management entity, either from the local cache or by
     * JTI from the Trust Registry, and appends it to {@code verifier_info}.
     *
     * <p>Per OID4VP + Trust Protocol 2.0: when a vqPS is injected, the Authorization Request
     * MUST use {@code scope} instead of {@code dcql_query} (they are mutually exclusive).
     * This method returns the scope so the caller can apply the substitution.</p>
     *
     * @param verifierInfo     the list to append to
     * @param managementEntity the current verification session
     * @return the vqPS scope if a statement was injected, or empty when no vqPS was requested
     * @throws IllegalStateException if an explicitly referenced vqPS cannot be resolved
     */
    private Optional<String> injectVqPs(List<VerifierInfoEntryDto> verifierInfo, Management managementEntity) {
        UUID jti = managementEntity.getVqpsJti();
        if (jti != null) {
            var statement = trustStatementCacheService.getVerificationQueryPublicStatement(
                            jti,
                            managementEntity.getConfigurationOverride()
                                    .verifierDidOrDefault(applicationProperties.getClientId()),
                            Instant.ofEpochMilli(managementEntity.getExpiresAt()))
                    .orElseThrow(() -> new IllegalStateException("Published vqPS is unavailable for JTI " + jti));
            try {
                trustStatementValidator.validateSignature(statement.jwt());
            } catch (JwtValidatorException e) {
                throw new IllegalStateException("Published vqPS signature validation failed for JTI " + jti, e);
            }
            verifierInfo.add(VerifierInfoEntryDto.ofJwt(statement.jwt()));
            return Optional.of(statement.scope());
        }

        String queryHash = managementEntity.getVqpsQueryHash();
        if (queryHash == null) {
            return Optional.empty();
        }
        if (vqpsCacheRepository.isEmpty()) {
            log.debug("VqpsCacheRepository not available – skipping vqPS injection for hash={}", queryHash);
            return Optional.empty();
        }
        var entry = vqpsCacheRepository.get().findById(queryHash);
        if (entry.isEmpty()) {
            log.warn("No vqPS found in DB for hash={} – skipping injection", queryHash);
            return Optional.empty();
        }
        var vqps = entry.get();
        if (!isVqPsValid(vqps.getJwt(), queryHash)) {
            return Optional.empty();
        }
        verifierInfo.add(VerifierInfoEntryDto.ofJwt(vqps.getJwt()));
        return Optional.ofNullable(vqps.getScope());
    }

    /**
     * Validates a vqPS JWT before injection: signature against the configured TMS issuer DID
     * (via the same {@link TrustStatementValidator} used for idTS/pvaTS) plus {@code exp}
     * freshness against the current system clock.
     *
     * @param jwt       the compact-serialized vqPS JWT
     * @param queryHash the cache PK – used in log messages
     * @return {@code true} if the JWT is signature-valid and not expired; {@code false} otherwise
     */
    private boolean isVqPsValid(String jwt, String queryHash) {
        try {
            var expDate = JWTParser.parse(jwt).getJWTClaimsSet().getExpirationTime();
            if (expDate == null || expDate.toInstant().isBefore(java.time.Instant.now())) {
                log.warn("vqPS JWT for hash={} is missing or past exp – skipping injection", queryHash);
                return false;
            }
        } catch (ParseException e) {
            log.warn("vqPS JWT for hash={} is unparseable – skipping injection: {}", queryHash, e.getMessage());
            return false;
        }
        try {
            trustStatementValidator.validateSignature(jwt);
            return true;
        } catch (JwtValidatorException e) {
            log.warn("vqPS signature verification failed for hash={} – skipping injection: {}", queryHash, e.getMessage());
            return false;
        }
    }

    /**
     * Verifies the signature of the given trust statement JWT via
     * {@link TrustStatementValidator#validateSignature(String)}.
     * If verification fails, the cache entry for the DID is invalidated
     * so that a fresh statement is fetched on the next request.
     *
     * @param jwt  the trust statement JWT to verify
     * @param type statement type label for logging ("idTS" or "pvaTS")
     * @param did  DID for cache invalidation and logging
     * @return {@code true} if verification succeeded; {@code false} if it failed
     */
    private boolean verifySignatureOrInvalidate(String jwt, String type, String did) {
        try {
            trustStatementValidator.validateSignature(jwt);
            return true;
        } catch (JwtValidatorException e) {
            log.warn("{} signature verification failed for DID {} – invalidating cache: {}", type, did, e.getMessage());
            trustStatementCacheService.invalidateAllTrustStatements(did);
            return false;
        }
    }
}
