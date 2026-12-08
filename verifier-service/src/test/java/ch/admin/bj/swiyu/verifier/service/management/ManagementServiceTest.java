package ch.admin.bj.swiyu.verifier.service.management;

import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationException;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationNotFoundException;
import ch.admin.bj.swiyu.verifier.domain.VerificationResultData;
import ch.admin.bj.swiyu.verifier.domain.management.ConfigurationOverride;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.domain.management.ManagementRepository;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlQuery;
import ch.admin.bj.swiyu.verifier.dto.VerificationClientErrorDto;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationRejectionDto;
import ch.admin.bj.swiyu.verifier.dto.management.CreateVerificationManagementDto;
import ch.admin.bj.swiyu.verifier.dto.management.ResponseModeTypeDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlQueryDto;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementCacheService;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.ECDHDecrypter;
import com.nimbusds.jose.crypto.ECDHEncrypter;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.util.JSONObjectUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class ManagementServiceTest {

    private ManagementRepository repository;
    private ApplicationProperties applicationProperties;
    private ManagementService service;
    private UUID id;

    @BeforeEach
    void setUp() {
        id = UUID.randomUUID();
        repository = mock(ManagementRepository.class);
        applicationProperties = mock(ApplicationProperties.class);
        ManagementTransactionalService managementTransactionalService = new ManagementTransactionalService(repository, applicationProperties);
        service = new ManagementService(applicationProperties, managementTransactionalService, Optional.empty(), Optional.empty());
    }

    @Test
    void createVerificationManagement_withDCQL_thenSuccess() {
        var dcqlQueryDto = mock(DcqlQueryDto.class);
        var dcqlQuery = mock(DcqlQuery.class);
        var requestDto = createRequestDto(ResponseModeTypeDto.DIRECT_POST, dcqlQueryDto);

        var management = mock(Management.class);
        when(repository.save(any(Management.class))).thenReturn(management);

        try (MockedStatic<ManagementMapper> managementMapper = mockStatic(ManagementMapper.class)) {
            managementMapper.when(() -> ManagementMapper.toManagementResponseDto(any(Management.class), any()))
                    .thenReturn(mock(ch.admin.bj.swiyu.verifier.dto.management.ManagementResponseDto.class));
            try (MockedStatic<DcqlMapper> dcqlMapper = mockStatic(DcqlMapper.class)) {
                dcqlMapper.when(() -> DcqlMapper.toDcqlQuery(any(DcqlQueryDto.class)))
                        .thenReturn(dcqlQuery);
                service.createVerificationManagement(requestDto);

                managementMapper.verify(() -> ManagementMapper.toManagementResponseDto(management, applicationProperties), times(1));
                verify(dcqlQuery, times(1)).addTrustedAuthorityDids(any());
            }
        }
        verify(repository).save(any(Management.class));
    }

    @Test
    void createVerificationManagement_whenNoDCQL_thenFailure() {
        var requestDto = createRequestDto(ResponseModeTypeDto.DIRECT_POST, null);

        var error = assertThrows(IllegalArgumentException.class, () -> service.createVerificationManagement(requestDto));
        assertEquals("dcql_query is required", error.getMessage());
    }

    @Test
    void createVerificationManagement_withPublishedVqpsJti_persistsJti() {
        UUID jti = UUID.randomUUID();
        var dcqlQueryDto = new DcqlQueryDto(List.of(), null);
        var dcqlQuery = mock(DcqlQuery.class);
        var requestDto = createRequestDto(ResponseModeTypeDto.DIRECT_POST, dcqlQueryDto, jti);
        var statementCache = mock(TrustStatementCacheService.class);
        when(applicationProperties.getClientId()).thenReturn("did:webvh:example.com:verifier");
        when(applicationProperties.getVerificationTTL()).thenReturn(300);
        when(statementCache.getVerificationQueryPublicStatement(
                eq(jti), eq("did:webvh:example.com:verifier"), any()))
                .thenReturn(Optional.of(new TrustStatementCacheService.ValidatedVqps(
                        "jwt",
                        "com.example.age",
                        java.util.Map.of(
                                "type", "DCQL",
                                "scope", "com.example.age",
                                "query", java.util.Map.of("credentials", List.of())))));
        service = new ManagementService(
                applicationProperties,
                new ManagementTransactionalService(repository, applicationProperties),
                Optional.empty(),
                Optional.of(statementCache));

        var management = mock(Management.class);
        var managementCaptor = ArgumentCaptor.forClass(Management.class);
        when(repository.save(any(Management.class))).thenReturn(management);
        try (MockedStatic<ManagementMapper> managementMapper = mockStatic(ManagementMapper.class);
             MockedStatic<DcqlMapper> dcqlMapper = mockStatic(DcqlMapper.class)) {
            managementMapper.when(() -> ManagementMapper.toManagementResponseDto(any(Management.class), any()))
                    .thenReturn(mock(ch.admin.bj.swiyu.verifier.dto.management.ManagementResponseDto.class));
            dcqlMapper.when(() -> DcqlMapper.toDcqlQuery(any(DcqlQueryDto.class))).thenReturn(dcqlQuery);

            service.createVerificationManagement(requestDto);
        }

        verify(repository).save(managementCaptor.capture());
        assertThat(managementCaptor.getValue().getVqpsJti()).isEqualTo(jti);
    }

    @Test
    void createVerificationManagement_withPublishedVqpsContainingNumbers_persistsJti() throws Exception {
        UUID jti = UUID.randomUUID();
        // DCQL allows numbers: array indices in claim paths and numeric claim values
        String dcqlJson = """
                {"credentials":[{"id":"c1","format":"dc+sd-jwt","meta":{"vct_values":["vct"]},
                  "claims":[{"path":["nationalities",0]},{"path":["age"],"values":[18]}]}]}""";
        var dcqlQueryDto = ManagementMapper.OBJECT_MAPPER.readValue(dcqlJson, DcqlQueryDto.class);
        // Parsed like the vqPS JWT claims (Nimbus yields Long for JSON numbers)
        var publishedQuery = JSONObjectUtils.parse(dcqlJson);
        var requestDto = createRequestDto(ResponseModeTypeDto.DIRECT_POST, dcqlQueryDto, jti);
        var statementCache = mock(TrustStatementCacheService.class);
        when(applicationProperties.getClientId()).thenReturn("did:webvh:example.com:verifier");
        when(applicationProperties.getVerificationTTL()).thenReturn(300);
        when(statementCache.getVerificationQueryPublicStatement(
                eq(jti), eq("did:webvh:example.com:verifier"), any()))
                .thenReturn(Optional.of(new TrustStatementCacheService.ValidatedVqps(
                        "jwt",
                        "com.example.age",
                        java.util.Map.of("type", "DCQL", "scope", "com.example.age", "query", publishedQuery))));
        service = new ManagementService(
                applicationProperties,
                new ManagementTransactionalService(repository, applicationProperties),
                Optional.empty(),
                Optional.of(statementCache));

        var managementCaptor = ArgumentCaptor.forClass(Management.class);
        when(repository.save(any(Management.class))).thenReturn(mock(Management.class));
        try (MockedStatic<ManagementMapper> managementMapper = mockStatic(ManagementMapper.class);
             MockedStatic<DcqlMapper> dcqlMapper = mockStatic(DcqlMapper.class)) {
            managementMapper.when(() -> ManagementMapper.toManagementResponseDto(any(Management.class), any()))
                    .thenReturn(mock(ch.admin.bj.swiyu.verifier.dto.management.ManagementResponseDto.class));
            dcqlMapper.when(() -> DcqlMapper.toDcqlQuery(any(DcqlQueryDto.class))).thenReturn(mock(DcqlQuery.class));

            service.createVerificationManagement(requestDto);
        }

        verify(repository).save(managementCaptor.capture());
        assertThat(managementCaptor.getValue().getVqpsJti()).isEqualTo(jti);
    }

    @Test
    void createVerificationManagement_withPublishedVqpsForDifferentQuery_failsBeforePersistence() {
        UUID jti = UUID.randomUUID();
        var dcqlQueryDto = new DcqlQueryDto(List.of(), null);
        var requestDto = createRequestDto(ResponseModeTypeDto.DIRECT_POST, dcqlQueryDto, jti);
        var statementCache = mock(TrustStatementCacheService.class);
        when(applicationProperties.getClientId()).thenReturn("did:webvh:example.com:verifier");
        when(applicationProperties.getVerificationTTL()).thenReturn(300);
        when(statementCache.getVerificationQueryPublicStatement(
                eq(jti), eq("did:webvh:example.com:verifier"), any()))
                .thenReturn(Optional.of(new TrustStatementCacheService.ValidatedVqps(
                        "jwt",
                        "com.example.age",
                        java.util.Map.of(
                                "type", "DCQL",
                                "scope", "com.example.age",
                                "query", java.util.Map.of(
                                        "credentials", List.of(java.util.Map.of("id", "different-query")))))));
        service = new ManagementService(
                applicationProperties,
                new ManagementTransactionalService(repository, applicationProperties),
                Optional.empty(),
                Optional.of(statementCache));

        assertThrows(IllegalArgumentException.class, () -> service.createVerificationManagement(requestDto));

        verify(repository, never()).save(any(Management.class));
    }

    @Test
    void createVerificationManagement_withNullRequest_throwsException() {
        assertThrows(IllegalArgumentException.class, () -> service.createVerificationManagement(null));
    }

    @Test
    void getManagementResponseDto_thenSuccess() {
        var management = mock(Management.class);
        when(management.isExpired()).thenReturn(false);
        when(repository.findById(id)).thenReturn(Optional.of(management));

        try (MockedStatic<ManagementMapper> managementMapper = mockStatic(ManagementMapper.class)) {
            managementMapper.when(() -> ManagementMapper.toManagementResponseDto(management, applicationProperties))
                    .thenReturn(mock(ch.admin.bj.swiyu.verifier.dto.management.ManagementResponseDto.class));

            service.getManagementResponseDto(id, null);
            managementMapper.verify(() -> ManagementMapper.toManagementResponseDto(management, applicationProperties), times(1));
        }

        verify(repository, never()).deleteById(any());
    }

    @Test
    void getManagementResponseDto_withUnknownId_throwsException() {
        when(repository.findById(id)).thenReturn(Optional.empty());
        assertThrows(VerificationNotFoundException.class, () -> service.getManagementResponseDto(id, null));
    }

    @Test
    void getManagementResponseDto_withExpired_shouldDelete() {
        var management = mock(Management.class);
        when(management.isExpired()).thenReturn(true);
        when(management.getId()).thenReturn(id);
        when(repository.findById(id)).thenReturn(Optional.of(management));
        when(management.getConfigurationOverride()).thenReturn(new ConfigurationOverride(null, null, null, null, null, null));
        assertThrows(VerificationNotFoundException.class, () -> service.getManagementResponseDto(id, null));
        verify(repository).deleteById(id);
    }

    @Test
    void getActiveManagementById_whenNotExpired_thenReturnsManagement() {
        var management = mock(Management.class);
        when(management.isExpired()).thenReturn(false);
        when(repository.findById(id)).thenReturn(Optional.of(management));

        var result = service.getActiveManagementById(id);

        assertThat(result).isSameAs(management);
    }

    @Test
    void getActiveManagementById_whenExpired_thenThrowsProcessClosedException() {
        var management = mock(Management.class);
        when(management.isExpired()).thenReturn(true);
        when(repository.findById(id)).thenReturn(Optional.of(management));

        assertThrows(ProcessClosedException.class, () -> service.getActiveManagementById(id));
    }

    @Test
    void getActiveManagementById_whenUnknownId_thenThrowsVerificationException() {
        when(repository.findById(id)).thenReturn(Optional.empty());

        assertThrows(VerificationException.class, () -> service.getActiveManagementById(id));
    }

    @NullSource
    @ParameterizedTest
    @ValueSource(strings = {"bd24c010-c11d-4db9-a389-d8d61abc7466"})
    void getManagementResponseDto_whenAcceptableResponseCode_shouldPassToTransactionalService(String input) {

        var uuid = input == null ? null : UUID.fromString(input);
        var transactionalService = spy(new ManagementTransactionalService(repository, applicationProperties));
        var mgmtService = new ManagementService(applicationProperties, transactionalService, Optional.empty(), Optional.empty());

        // when
        doReturn(mock(Management.class)).when(transactionalService).findAndHandleExpiration(id, uuid);

        // call function
        try (MockedStatic<ManagementMapper> managementMapper = mockStatic(ManagementMapper.class)) {
            managementMapper.when(() -> ManagementMapper.toManagementResponseDto(any(Management.class), any()))
                    .thenReturn(mock(ch.admin.bj.swiyu.verifier.dto.management.ManagementResponseDto.class));

            mgmtService.getManagementResponseDto(id, uuid);
            verify(transactionalService, times(1)).findAndHandleExpiration(id, uuid);
        }
    }

    @Test
    void removeExpiredManagements_shouldDelete() {
        service.removeExpiredManagements();
        verify(repository).deleteByExpiresAtIsBefore(anyLong());
    }

    @Test
    void createVerificationManagement_withDirectPostJwt_thenSuccess() {
        var dcqlQueryDto = mock(DcqlQueryDto.class);
        var dcqlQuery = mock(DcqlQuery.class);
        var requestDto = createRequestDto(ResponseModeTypeDto.DIRECT_POST_JWT, dcqlQueryDto);

        var management = mock(Management.class);
        var managementCaptor = ArgumentCaptor.forClass(Management.class);
        when(repository.save(any(Management.class))).thenReturn(management);

        try (MockedStatic<ManagementMapper> managementMapper = mockStatic(ManagementMapper.class)) {
            managementMapper.when(() -> ManagementMapper.toManagementResponseDto(any(Management.class), any()))
                    .thenReturn(mock(ch.admin.bj.swiyu.verifier.dto.management.ManagementResponseDto.class));
            try (MockedStatic<DcqlMapper> dcqlMapper = mockStatic(DcqlMapper.class)) {
                dcqlMapper.when(() -> DcqlMapper.toDcqlQuery(any(DcqlQueryDto.class)))
                        .thenReturn(dcqlQuery);
                service.createVerificationManagement(requestDto);

                managementMapper.verify(() -> ManagementMapper.toManagementResponseDto(management, applicationProperties), times(1));
            }
        }

        verify(repository).save(managementCaptor.capture());
        var savedManagement = managementCaptor.getValue();
        var responseSpec = savedManagement.getResponseSpecification();
        assertThat(responseSpec.getEncryptedResponseEncValuesSupported()).isNotEmpty();
        assertThat(responseSpec.getJwks()).isNotEmpty();
        assertThat(responseSpec.getJwksPrivate()).isNotEmpty();
        JWKSet jwkSet = assertDoesNotThrow(() -> JWKSet.parse(responseSpec.getJwks()));
        assertThat(jwkSet.containsNonPublicKeys()).isFalse();
        JWKSet jwkSetPrivate = assertDoesNotThrow(() -> JWKSet.parse(responseSpec.getJwksPrivate()));
        assertThat(jwkSetPrivate.containsNonPublicKeys()).isTrue();

        // Validate that keys can be indeed be used together by doing a dry run of the encryption
        for (JWK jwk : jwkSet.getKeys()) {
            assertThat(jwk.getAlgorithm()).as("For OID4VP algorithm MUST be not null").isNotNull();
            assertThat(jwk.getAlgorithm()).as("For swiss profile verification 1.0 only ECDH-ES is supported").isEqualTo(JWEAlgorithm.ECDH_ES);
            // This part would be done by the wallet
            var encryptionMethod = EncryptionMethod.parse(responseSpec.getEncryptedResponseEncValuesSupported().getFirst());
            JWEObject jweObject = new JWEObject(
                    new JWEHeader.Builder(JWEAlgorithm.ECDH_ES, encryptionMethod).keyID(jwk.getKeyID()).build(),
                    new Payload("Test")
            );
            assertDoesNotThrow(() -> jweObject.encrypt(new ECDHEncrypter(jwk.toECKey())));

            var encryptedObject = jweObject.serialize();

            // In the verifier we decrypt now with the private key
            var parsedJWE = assertDoesNotThrow(() -> JWEObject.parse(encryptedObject));
            var privateKey = assertDoesNotThrow(() -> jwkSetPrivate.getKeyByKeyId(parsedJWE.getHeader().getKeyID()).toECKey());
            assertDoesNotThrow(() -> parsedJWE.decrypt(new ECDHDecrypter(privateKey)));
            assertEquals("Test", parsedJWE.getPayload().toString());
        }
    }

    @Test
    void markVerificationSucceeded_withValidRequest_returnsRedirectURI() {
        var transactionalService = mock(ManagementTransactionalService.class);
        var mgmtService = new ManagementService(applicationProperties, transactionalService, Optional.empty(), Optional.empty());
        var managementId = UUID.randomUUID();
        var expected = URI.create("https://wallet.example/callback?response_code=abc");
        var data = VerificationResultData.builder().build();
        when(transactionalService.markVerificationDone(managementId, data)).thenReturn(expected);
        var dto = mgmtService.markVerificationDone(managementId, data);
        assertThat(dto.redirectURI()).isEqualTo(expected);
        verify(transactionalService).markVerificationDone(managementId, data);
    }

    @Test
    void markVerificationFailedDueToClientRejection_shouldReturnNullRedirect_andPersistFailure() {
        var transactionalService = mock(ManagementTransactionalService.class);
        var mgmtService = new ManagementService(applicationProperties, transactionalService, Optional.empty(), Optional.empty());
        var managementId = UUID.randomUUID();
        var rejection = new VerificationPresentationRejectionDto(VerificationClientErrorDto.CLIENT_REJECTED, "reason");
        var dto = mgmtService.markVerificationFailedDueToClientRejection(managementId, rejection);
        assertThat(dto.redirectURI()).isNull();
        verify(transactionalService).markVerificationRejected(managementId, rejection);
    }

    private CreateVerificationManagementDto createRequestDto(ResponseModeTypeDto responseModeTypeDto, DcqlQueryDto dcqlQueryDto) {
        return createRequestDto(responseModeTypeDto, dcqlQueryDto, null);
    }

    private CreateVerificationManagementDto createRequestDto(
            ResponseModeTypeDto responseModeTypeDto, DcqlQueryDto dcqlQueryDto, UUID vqpsJti) {
        return new CreateVerificationManagementDto(
                List.of("did:example:123"),
                false,
                responseModeTypeDto,
                null,
                dcqlQueryDto,
                null,
                vqpsJti,
                null
        );
    }
}