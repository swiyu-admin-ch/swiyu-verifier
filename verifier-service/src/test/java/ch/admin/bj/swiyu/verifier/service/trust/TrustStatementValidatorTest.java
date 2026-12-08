package ch.admin.bj.swiyu.verifier.service.trust;

import ch.admin.bj.swiyu.jwtvalidator.DidJwtValidator;
import ch.admin.bj.swiyu.statuslist.TokenStatusListVerifier;
import ch.admin.bj.swiyu.statuslist.dto.StatusVerificationResultDto;
import ch.admin.bj.swiyu.statuslist.dto.TokenStatusListTokenDto;
import ch.admin.bj.swiyu.verifier.common.config.CacheProperties;
import ch.admin.bj.swiyu.verifier.common.config.TrustRegistryProperties;
import ch.admin.bj.swiyu.verifier.service.publickey.DidResolverFacade;
import ch.admin.bj.swiyu.verifier.service.statuslist.StatusListCacheService;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TrustStatementValidatorTest {

    private DidJwtValidator trustStatementDidJwtValidator;
    private TrustRegistryProperties trustRegistryProperties;
    private TokenStatusListTokenDto statusListTokenDto;

    private TrustStatementValidator validator;
    private ECKey testKey;
    private String testJwt;
    private long expiry;
    private static final int DEFAULT_VALIDITY_SECONDS = 3000;
    private static final String ISS = "did:webvh:scid:example.com";
    private static final String KID = ISS + "#key-1";
    private static final String STATUS_LIST_URI = "https://www.example.com/statuslist/1";

    @BeforeEach
    void setUp() throws JOSEException, IOException {
        testKey = new ECKeyGenerator(Curve.P_256).algorithm(JWSAlgorithm.ES256).keyID(KID).keyUse(KeyUse.SIGNATURE).generate();
        trustStatementDidJwtValidator = mock(DidJwtValidator.class);
        trustRegistryProperties = mock(TrustRegistryProperties.class);
        StatusListCacheService statusListCacheService = mock(StatusListCacheService.class);
        CacheProperties cacheProperties = mock(CacheProperties.class);
        DidResolverFacade keyLoader = mock(DidResolverFacade.class);
        TokenStatusListVerifier statusListVerifier = mock(TokenStatusListVerifier.class);
        validator = new TrustStatementValidator(
                trustStatementDidJwtValidator,
                trustRegistryProperties,
                cacheProperties,
                statusListCacheService,
                keyLoader,
                statusListVerifier);
        when(trustStatementDidJwtValidator.getAndValidateResolutionUrl(anyString())).thenReturn("TEST");
        when(trustStatementDidJwtValidator.getDidString(anyString())).thenReturn(ISS);
        when(keyLoader.resolveKey(eq(KID))).thenReturn(testKey.toPublicJWK());
        statusListTokenDto = mock(TokenStatusListTokenDto.class);
        when(statusListTokenDto.getJwsHeader()).thenReturn(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(KID).build());
        when(statusListCacheService.getTokenStatusListTokenByUri(eq(STATUS_LIST_URI))).thenReturn(statusListTokenDto);

        expiry = Instant.now().plusSeconds(DEFAULT_VALIDITY_SECONDS).getEpochSecond();
        when(statusListTokenDto.getExp()).thenReturn(expiry+100); // Adding some seconds here to use by default expiry form token status list 
        when(statusListTokenDto.getTtl()).thenReturn(DEFAULT_VALIDITY_SECONDS);
        var verificationResult = mock(StatusVerificationResultDto.class);
        when(statusListVerifier.verifyStatus(any(), any())).thenReturn(verificationResult);
        when(verificationResult.valid()).thenReturn(true);

        when(trustRegistryProperties.getMaxCacheTtlSeconds()).thenReturn(Long.valueOf(DEFAULT_VALIDITY_SECONDS));
        testJwt = buildExpiringJWT(expiry);
    }


    @Test
    void testTrustStatementValidityWindow_whenValid_minimumGivenFromExpiry() {
        var validity = assertDoesNotThrow(() -> validator.trustStatementValidityWindow(testJwt));
        assertThat(validity.isValid()).isTrue();
        assertThat(validity.valditiyWindow())
                .isGreaterThanOrEqualTo(
                        TimeUnit.SECONDS.toNanos(expiry) - TimeUnit.MILLISECONDS.toNanos(Instant.now().toEpochMilli()))
                .isLessThanOrEqualTo(TimeUnit.SECONDS.toNanos(DEFAULT_VALIDITY_SECONDS));
    }

    @Test
    void testTrustStatementValidityWindow_whenValid_minimumGivenFromStatusListTTL() {
        int ttl = 2; // 2 Seconds
        when(statusListTokenDto.getTtl()).thenReturn(ttl);
        var validity = assertDoesNotThrow(() -> validator.trustStatementValidityWindow(testJwt));
        assertThat(validity.isValid()).isTrue();
        assertThat(validity.valditiyWindow()).isGreaterThan(0).isLessThanOrEqualTo(TimeUnit.SECONDS.toNanos(ttl));
    }

    @Test
    void testTrustStatementValidityWindow_whenValid_minimumGivenFromStatusListExpiry() {
        int closerExpirySeconds = 2;
        var closerExpiry = Instant.now().plusSeconds(closerExpirySeconds).getEpochSecond();
        when(statusListTokenDto.getExp()).thenReturn(closerExpiry);
        var validity = assertDoesNotThrow(() -> validator.trustStatementValidityWindow(testJwt));
        assertThat(validity.isValid()).isTrue();
        assertThat(validity.valditiyWindow())
                .isGreaterThanOrEqualTo(
                        TimeUnit.SECONDS.toNanos(closerExpiry) - TimeUnit.MILLISECONDS.toNanos(Instant.now().toEpochMilli()))
                .isLessThanOrEqualTo(TimeUnit.SECONDS.toNanos(closerExpirySeconds));
    }

    @Test
    void testTrustStatementValidityWindow_whenMaxCacheTtlIsZero_capIsDisabled() {
        when(trustRegistryProperties.getMaxCacheTtlSeconds()).thenReturn(0L);
        var validity = assertDoesNotThrow(() -> validator.trustStatementValidityWindow(testJwt));
        assertThat(validity.isValid()).isTrue();
        assertThat(validity.valditiyWindow()).isGreaterThan(0);
    }

    @Test
    void testTrustStatementValidityWindow_whenValid_minimumGivenFromMaxCacheTTLConfig(){
        int ttl = 2;
        when(trustRegistryProperties.getMaxCacheTtlSeconds()).thenReturn(Long.valueOf(ttl));
        var validity = assertDoesNotThrow(() -> validator.trustStatementValidityWindow(testJwt));
        assertThat(validity.isValid()).isTrue();
        assertThat(validity.valditiyWindow()).isGreaterThan(0).isLessThanOrEqualTo(TimeUnit.SECONDS.toNanos(ttl));
    }

    private String buildExpiringJWT(long expiry) {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(testKey.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                    .issuer(ISS)
                    .claim("exp", expiry)
                    .claim("status", Map.of(
                        "status_list", Map.of(
                            "idx", 1,
                            "uri", STATUS_LIST_URI
                        )
                    ))
                    .build());
        assertDoesNotThrow(() -> jwt.sign(new ECDSASigner(testKey)));
        return jwt.serialize();
    }
}
