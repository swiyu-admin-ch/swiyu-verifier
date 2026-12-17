package ch.admin.bj.swiyu.verifier.service.trust;

import ch.admin.bj.swiyu.jwtvalidator.JwtValidatorException;
import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import ch.admin.bj.swiyu.verifier.domain.management.ConfigurationOverride;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.dto.requestobject.RequestObjectDto;
import ch.admin.bj.swiyu.verifier.dto.requestobject.VerifierInfoEntryDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlQueryDto;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link TrustStatementInjectionService}.
 *
 * <p>Verifies that the correct subset of {@code pvaTS} JWTs is selected and injected
 * based on the {@code authorized_fields} claim and the requested DCQL claim paths.</p>
 */
class TrustStatementInjectionServiceTest {

    private static final String VERIFIER_DID = "did:webvh:example.com:verifier";
    private static final byte[] HMAC_SECRET = new byte[32];

    private TrustStatementCacheService cacheService;
    private TrustStatementValidator validator;
    private TrustStatementInjectionService injectionService;
    private Management managementEntity;

    @BeforeEach
    void setUp() {
        cacheService = mock(TrustStatementCacheService.class);
        validator = mock(TrustStatementValidator.class);
        // no-op signatures by default
        doNothing().when(validator).validateSignature(anyString());

        ApplicationProperties applicationProperties = mock(ApplicationProperties.class);
        when(applicationProperties.getClientId()).thenReturn(VERIFIER_DID);

        managementEntity = mock(Management.class);
        ConfigurationOverride override = mock(ConfigurationOverride.class);
        when(managementEntity.getConfigurationOverride()).thenReturn(override);
        when(override.verifierDidOrDefault(anyString())).thenReturn(VERIFIER_DID);
        when(managementEntity.getVqpsQueryHash()).thenReturn(null);

        injectionService = new TrustStatementInjectionService(
                applicationProperties, cacheService, validator, Optional.empty());
    }

    // --- pvaTS selection tests ---

    @Test
    void injectVerifierInfo_withMultiplePvaTs_injectsAllValidOnes() throws Exception {
        String pvaTsPAN = buildJwt(List.of("personal_administrative_number"), Instant.now().plusSeconds(3600));
        String pvaTsBirth = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));
        String pvaTsAddress = buildJwt(List.of("address"), Instant.now().plusSeconds(3600));

        String idTs = buildJwt(List.of(), Instant.now().plusSeconds(3600));

        when(cacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTs);
        when(cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(pvaTsPAN, pvaTsBirth, pvaTsAddress));

        RequestObjectDto base = RequestObjectDto.builder().build();

        RequestObjectDto result = injectionService.injectVerifierInfo(base, VERIFIER_DID, managementEntity);

        assertThat(result.getVerifierInfo()).hasSize(4) // idTS + all 3 pvaTS
                .anySatisfy(entry -> assertThat(entry.getData()).isEqualTo(idTs))
                .anySatisfy(entry -> assertThat(entry.getData()).isEqualTo(pvaTsPAN))
                .anySatisfy(entry -> assertThat(entry.getData()).isEqualTo(pvaTsBirth))
                .anySatisfy(entry -> assertThat(entry.getData()).isEqualTo(pvaTsAddress));
    }

    @Test
    void injectVerifierInfo_whenOneOfMultiplePvaTsInvalid_thenAllOtherValidPvaTsAreStillInjected() throws Exception {
        String validPvaTsPAN = buildJwt(List.of("ahv_number"), Instant.now().plusSeconds(3600));
        String invalidPvaTs = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));
        String validPvaTsAddress = buildJwt(List.of("address"), Instant.now().plusSeconds(3600));
        String idTs = buildJwt(List.of(), Instant.now().plusSeconds(3600));

        when(cacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTs);
        when(cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(validPvaTsPAN, invalidPvaTs, validPvaTsAddress));

        // The invalid statement is deliberately placed in the middle: a failed signature
        // verification must not abort the loop and drop the valid statement after it.
        doThrow(new JwtValidatorException("bad signature")).when(validator).validateSignature(eq(invalidPvaTs));

        RequestObjectDto result = injectionService.injectVerifierInfo(
                RequestObjectDto.builder().build(), VERIFIER_DID, managementEntity);

        var injectedJwts = result.getVerifierInfo().stream().map(VerifierInfoEntryDto::getData).toList();
        assertThat(injectedJwts)
                .as("idTS and every valid pvaTS must be injected, the invalid pvaTS must be skipped")
                .containsExactlyInAnyOrder(idTs, validPvaTsPAN, validPvaTsAddress)
                .doesNotContain(invalidPvaTs);
        verify(cacheService).invalidateAllTrustStatements(VERIFIER_DID);
    }

    @Test
    void injectVerifierInfo_withNoPvaTs_returnsRequestObjectWithOnlyIdTs() throws Exception {
        String idTs = buildJwt(List.of(), Instant.now().plusSeconds(3600));
        when(cacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTs);
        when(cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID)).thenReturn(List.of());

        RequestObjectDto result = injectionService.injectVerifierInfo(RequestObjectDto.builder().build(), VERIFIER_DID, managementEntity);

        assertThat(result.getVerifierInfo()).hasSize(1);
        assertThat(result.getVerifierInfo().getFirst().getData()).isEqualTo(idTs);
    }

    @Test
    void injectVerifierInfo_whenPvaTsSignatureInvalid_thenSkippedAndCacheInvalidated() throws Exception {
        String pvaTsPAN = buildJwt(List.of("personal_administrative_number"), Instant.now().plusSeconds(3600));
        String idTs = buildJwt(List.of(), Instant.now().plusSeconds(3600));

        when(cacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTs);
        when(cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(pvaTsPAN));

        // idTS signature ok, pvaTS fails
        doNothing().when(validator).validateSignature(eq(idTs));
        doThrow(new JwtValidatorException("bad sig")).when(validator).validateSignature(eq(pvaTsPAN));

        RequestObjectDto result = injectionService.injectVerifierInfo(RequestObjectDto.builder().build(), VERIFIER_DID, managementEntity);

        // idTS injected, pvaTS skipped
        assertThat(result.getVerifierInfo()).hasSize(1);
        assertThat(result.getVerifierInfo().getFirst().getData()).isEqualTo(idTs);
        verify(cacheService).invalidateAllTrustStatements(VERIFIER_DID);
    }

    @Test
    void injectVerifierInfo_whenIdTsSignatureInvalid_thenRequestObjectReturnedWithoutVerifierInfo() throws Exception {
        String idTs = buildJwt(List.of(), Instant.now().plusSeconds(3600));
        when(cacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTs);
        when(cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID)).thenReturn(List.of());
        doThrow(new JwtValidatorException("bad sig")).when(validator).validateSignature(eq(idTs));

        RequestObjectDto base = RequestObjectDto.builder().build();
        RequestObjectDto result = injectionService.injectVerifierInfo(base, VERIFIER_DID, managementEntity);

        assertThat(result.getVerifierInfo()).isNull();
        verify(cacheService).invalidateAllTrustStatements(VERIFIER_DID);
    }

    @Test
    void injectVerifierInfo_whenPvaTsHasNoAuthorizedFields_thenAlwaysInjected() throws Exception {
        // pvaTS without authorized_fields should be included unconditionally
        String pvaTsNoFields = buildJwtNoAuthorizedFields(Instant.now().plusSeconds(3600));
        String idTs = buildJwt(List.of(), Instant.now().plusSeconds(3600));

        when(cacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTs);
        when(cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(pvaTsNoFields));

        RequestObjectDto result = injectionService.injectVerifierInfo(RequestObjectDto.builder().build(), VERIFIER_DID, managementEntity);

        assertThat(result.getVerifierInfo()).hasSize(2);
    }

    @Test
    void injectVerifierInfo_whenNoCacheAvailable_thenOriginalRequestObjectReturned() {
        when(cacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(null);
        when(cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID)).thenReturn(List.of());

        RequestObjectDto base = RequestObjectDto.builder().clientId("test").build();
        RequestObjectDto result = injectionService.injectVerifierInfo(base, VERIFIER_DID, managementEntity);

        assertThat(result).isSameAs(base);
    }

    @Test
    void injectVerifierInfo_withPublishedVqpsJti_injectsStatementAndUsesScope() {
        UUID jti = UUID.randomUUID();
        String jwt = "published-vqps-jwt";
        var expiry = Instant.now().plusSeconds(3600);
        var vqPS = TrustTestUtils.createVQPS(
                VERIFIER_DID,
                jti,
                expiry,
                "com.example.age",
                Map.of());
        var vqPSCacheObject = new ValidatedPublicStatement(jwt, true, expiry.toEpochMilli(), vqPS);
        when(managementEntity.getVqpsJti()).thenReturn(jti);
        when(managementEntity.getExpiresAt()).thenReturn(expiry.toEpochMilli());
        when(cacheService.getVerificationQueryPublicStatement(
                eq(jti), eq(VERIFIER_DID), any(Instant.class)))
                .thenReturn(Optional.of(vqPSCacheObject));

        var result = injectionService.injectVerifierInfo(
                RequestObjectDto.builder().dcqlQuery(mock(DcqlQueryDto.class)).build(),
                VERIFIER_DID,
                managementEntity);

        assertThat(result.getScope()).isEqualTo("com.example.age");
        assertThat(result.getDcqlQuery()).isNull();
        assertThat(result.getVerifierInfo())
                .singleElement()
                .satisfies(entry -> assertThat(entry.getData()).isEqualTo(jwt));
    }

    // --- helpers ---


    private static String buildJwt(List<String> authorizedFields, Instant exp) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .claim("authorized_fields", authorizedFields)
                .expirationTime(Date.from(exp))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(HMAC_SECRET));
        return jwt.serialize();
    }

    private static String buildJwtNoAuthorizedFields(Instant exp) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .expirationTime(Date.from(exp))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(HMAC_SECRET));
        return jwt.serialize();
    }
}

