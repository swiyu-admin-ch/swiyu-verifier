package ch.admin.bj.swiyu.verifier.infrastructure.health;

import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import ch.admin.bj.swiyu.verifier.domain.management.ConfigurationOverride;
import ch.admin.bj.swiyu.verifier.service.JwtSigningService;
import ch.admin.bj.swiyu.verifier.service.publickey.DidResolverFacade;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.Ed25519Signer;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyType;
import com.nimbusds.jose.jwk.OctetKeyPair;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.OctetKeyPairGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import java.util.stream.Stream;

import static ch.admin.bj.swiyu.verifier.service.oid4vp.test.fixtures.DidResolverTestHelper.stubResolveKey;
import static ch.admin.bj.swiyu.verifier.service.oid4vp.test.fixtures.DidResolverTestHelper.stubResolveKeyFailure;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link SigningKeyVerificationHealthChecker}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SigningKeyVerificationHealthCheckerTest {

    private static final String TEST_DID = "did:example:123";
    private static final String TEST_VERIFICATION_METHOD = TEST_DID + "#key-1";
    private static final String FRAGMENT = "key-1";
    private static final String DETAIL_SIGNING_KEY = "signingKeyVerificationMethod";
    private static final String DETAIL_SIGNING_ERROR = "signingError";
    private static final String NOT_CONFIGURED = "not configured";
    private static final String VERIFICATION_FAILED = "Verification failed for";

    @Mock
    private DidResolverFacade didResolverFacade;

    @Mock
    private ApplicationProperties applicationProperties;

    @Mock
    private JwtSigningService jwtSigningService;

    @Mock
    private HealthCheckProperties healthCheckProperties;

    private SigningKeyVerificationHealthChecker healthChecker;

    private ECKey testKey;

    @BeforeEach
    void setUp() throws Exception {
        healthChecker = new SigningKeyVerificationHealthChecker(
                didResolverFacade,
                applicationProperties,
                jwtSigningService,
                healthCheckProperties
        );

        // Health checks are enabled by default
        when(healthCheckProperties.isSigningKeyVerificationEnabled()).thenReturn(true);

        // Generate a test EC key pair
        testKey = new ECKeyGenerator(Curve.P_256)
                .keyID("test-key")
                .generate();

        // Default setup for successful cases
        when(applicationProperties.getSigningKeyVerificationMethod()).thenReturn(TEST_VERIFICATION_METHOD);
    }

    @ParameterizedTest(name = "verification method = {0}")
    @MethodSource("configuredVerificationMethods")
    void performCheck_shouldResolveConfiguredVerificationMethod(String verificationMethod) throws JOSEException {
        // Given
        when(applicationProperties.getSigningKeyVerificationMethod()).thenReturn(verificationMethod);
        stubResolveKey(didResolverFacade, verificationMethod, testKey.toPublicJWK());
        stubSigning(testKey);

        // When
        Health health = performCheck();

        // Then
        verify(didResolverFacade, times(1)).resolveKey(verificationMethod);
        assertThat(health.getStatus()).isEqualTo(Status.UP);
    }

    private static Stream<String> configuredVerificationMethods() {
        return Stream.of(
                TEST_DID + "#" + FRAGMENT,
                TEST_DID
        );
    }

    @ParameterizedTest(name = "verification method = [{0}]")
    @MethodSource("unconfiguredVerificationMethods")
    void performCheck_shouldReturnUp_whenVerificationMethodIsNotConfigured(String verificationMethod) {
        // Given – no static key configured (dynamic key management scenario)
        when(applicationProperties.getSigningKeyVerificationMethod()).thenReturn(verificationMethod);

        // When
        Health health = performCheck();

        // Then
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry(DETAIL_SIGNING_KEY, NOT_CONFIGURED);
        verifyNoInteractions(didResolverFacade, jwtSigningService);
    }

    private static Stream<String> unconfiguredVerificationMethods() {
        return Stream.of(null, "   ");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("signingKeyScenarios")
    void performCheck_shouldVerifySignatureAccordingToResolvedKeyType(
            String scenario, JWK signingKey, JWK resolvedKey, Status expectedStatus) throws JOSEException {
        // Given
        stubResolveKey(didResolverFacade, TEST_VERIFICATION_METHOD, resolvedKey);
        stubSigning(signingKey);

        // When
        Health health = performCheck();

        // Then
        assertThat(health.getStatus()).isEqualTo(expectedStatus);
        if (Status.UP.equals(expectedStatus)) {
            assertThat(health.getDetails()).containsEntry(DETAIL_SIGNING_KEY, TEST_VERIFICATION_METHOD);
        } else {
            assertThat(health.getDetails().get(DETAIL_SIGNING_KEY))
                    .asString()
                    .contains(VERIFICATION_FAILED);
        }
    }

    private static Stream<Arguments> signingKeyScenarios() throws JOSEException {
        ECKey ecKey = new ECKeyGenerator(Curve.P_256).keyID("ec-signing-key").generate();
        ECKey otherEcKey = new ECKeyGenerator(Curve.P_256).keyID("other-ec-key").generate();
        OctetKeyPair ed25519Key = new OctetKeyPairGenerator(Curve.Ed25519).keyID("ed25519-signing-key").generate();
        OctetKeyPair otherEd25519Key = new OctetKeyPairGenerator(Curve.Ed25519).keyID("other-ed25519-key").generate();

        return Stream.of(
                Arguments.of("EC signature verified with the resolved EC key",
                        ecKey, ecKey.toPublicJWK(), Status.UP),
                Arguments.of("EC signature rejected for another EC key",
                        ecKey, otherEcKey.toPublicJWK(), Status.DOWN),
                Arguments.of("Ed25519 signature verified with the resolved Ed25519 key",
                        ed25519Key, ed25519Key.toPublicJWK(), Status.UP),
                Arguments.of("Ed25519 signature rejected for another Ed25519 key",
                        ed25519Key, otherEd25519Key.toPublicJWK(), Status.DOWN)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("signingFailureScenarios")
    void performCheck_shouldReturnDown_whenSigningCapabilityCannotBeVerified(SigningFailure failure) throws Exception {
        // Given
        switch (failure) {
            case DID_RESOLUTION_FAILURE -> stubResolveKeyFailure(didResolverFacade, TEST_VERIFICATION_METHOD);
            case SIGNING_FAILURE -> stubFailingSigning();
            case UNSUPPORTED_KEY_TYPE -> stubUnsupportedKeyType();
        }

        // When
        Health health = performCheck();

        // Then
        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsKey(DETAIL_SIGNING_ERROR);
    }

    private static Stream<SigningFailure> signingFailureScenarios() {
        return Stream.of(SigningFailure.values());
    }

    /**
     * Scenarios in which the signing capability cannot be verified, so the check has to fail closed.
     */
    private enum SigningFailure {
        /** The verification method cannot be resolved from the DID document. */
        DID_RESOLUTION_FAILURE("the DID cannot be resolved"),
        /** The configured signing key cannot sign the test JWT. */
        SIGNING_FAILURE("signing the test JWT fails"),
        /** The resolved key uses a key type the check does not support. */
        UNSUPPORTED_KEY_TYPE("the resolved key type is unsupported");

        private final String description;

        SigningFailure(String description) {
            this.description = description;
        }

        @Override
        public String toString() {
            return description;
        }
    }

    @Test
    void scheduledCheck_shouldReturnUpWithDisabledDetail_whenSigningKeyVerificationIsDisabled() {
        // Given
        when(healthCheckProperties.isSigningKeyVerificationEnabled()).thenReturn(false);

        // When
        healthChecker.scheduledCheck();

        // Then
        Health health = healthChecker.getHealthResult();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry(DETAIL_SIGNING_KEY, "disabled");
        verifyNoInteractions(didResolverFacade, jwtSigningService);
    }

    /**
     * Runs the check under test and returns the resulting health.
     *
     * @return the health reported by the checker
     */
    private Health performCheck() {
        Health.Builder builder = Health.up();
        healthChecker.performCheck(builder);
        return builder.build();
    }

    /**
     * Stubs {@link JwtSigningService} to return a JWT signed with the given key, using the JWS
     * algorithm matching the key type.
     *
     * @param signingKey the key pair used for signing
     * @throws JOSEException if no signer can be created for the key
     */
    private void stubSigning(JWK signingKey) throws JOSEException {
        JWSSigner signer = signerFor(signingKey);
        JWSAlgorithm algorithm = signingKey instanceof OctetKeyPair ? JWSAlgorithm.Ed25519 : JWSAlgorithm.ES256;
        when(jwtSigningService.signJwt(any(), any(ConfigurationOverride.class)))
                .thenAnswer(invocation -> {
                    JWTClaimsSet claimsSet = invocation.getArgument(0, JWTClaimsSet.class);
                    JWSHeader header = new JWSHeader.Builder(algorithm)
                            .keyID("did:override#key1")
                            .type(new JOSEObjectType("oauth-authz-req+jwt"))
                            .build();
                    SignedJWT signedJwt = new SignedJWT(header, claimsSet);
                    signedJwt.sign(signer);
                    return signedJwt;
                });
    }

    /**
     * Creates the signer matching the key type of the given key.
     *
     * @param signingKey the key pair used for signing
     * @return a signer able to sign with the given key
     * @throws JOSEException if no signer can be created for the key
     */
    private static JWSSigner signerFor(JWK signingKey) throws JOSEException {
        return signingKey instanceof OctetKeyPair octetKeyPair
                ? new Ed25519Signer(octetKeyPair)
                : new ECDSASigner(signingKey.toECKey());
    }

    /**
     * Stubs the signing service to return a JWT signed by a signer that fails.
     *
     * @throws JOSEException if the failing signer cannot be stubbed
     */
    private void stubFailingSigning() throws JOSEException {
        stubResolveKey(didResolverFacade, TEST_VERIFICATION_METHOD, testKey.toPublicJWK());
        JWSSigner failingSigner = mock(JWSSigner.class);
        doThrow(new JOSEException("Signing failed")).when(failingSigner).sign(any(), any());
        when(jwtSigningService.signJwt(any(), any(ConfigurationOverride.class)))
                .thenAnswer(invocation -> {
                    JWTClaimsSet claimsSet = invocation.getArgument(0, JWTClaimsSet.class);
                    SignedJWT signedJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256), claimsSet);
                    signedJwt.sign(failingSigner);
                    return signedJwt;
                });
    }

    /**
     * Stubs the DID resolution to return a key with a key type the check does not support.
     *
     * @throws JOSEException if the signing stub cannot be created
     */
    private void stubUnsupportedKeyType() throws JOSEException {
        JWK unsupportedKey = mock(JWK.class);
        when(unsupportedKey.getKeyType()).thenReturn(KeyType.parse("unsupported"));
        stubResolveKey(didResolverFacade, TEST_VERIFICATION_METHOD, unsupportedKey);
        stubSigning(testKey);
    }
}
