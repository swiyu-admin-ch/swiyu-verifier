package ch.admin.bj.swiyu.verifier.infrastructure.security;

import ch.admin.bj.swiyu.verifier.PostgreSQLContainerInitializer;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests the monitoring (actuator) API resource server with DPoP-bound access tokens (RFC 9449).
 * DPoP support is enabled via the application.security.monitoring.dpop-resource-server-enabled flag.
 */
@SpringBootTest()
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgreSQLContainerInitializer.class)
class MonitoringOAuthSingleKeyDPoPIT {
    static final String INFO_ENDPOINT = "/actuator/info";
    static final String MOCK_MVC_BASE_URL = "http://localhost";
    /**
     * Using Spring Single Key. In production one should use the full OAuth configuration.
     * Spring Security only supports RSA for single hardcoded key.
     * This is though enough for this test of the security chain
     */
    static RSAKey oauthKey;
    /**
     * This key represents a key held by the business issuer used to sign the DPoP requests
     */
    static ECKey businessIssuerKey;
    static Path oauthPublicKeyPath = Path.of("target/test/public-key-monitoring-dpop.pem");

    @Autowired
    private MockMvc mvc;

    @BeforeAll
    static void setupKey() throws Exception {
        oauthKey = new RSAKeyGenerator(2048).generate();
        businessIssuerKey = new ECKeyGenerator(Curve.P_256).generate();
        // Write as pem to be loaded by Spring security
        String base64EncodedOAuthPublicKey = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(oauthKey.toRSAPublicKey().getEncoded());
        String pemOAuthPublicKey = "-----BEGIN PUBLIC KEY-----\n" + base64EncodedOAuthPublicKey + "\n-----END PUBLIC KEY-----";
        Files.createDirectories(oauthPublicKeyPath.getParent());
        Files.createFile(oauthPublicKeyPath);
        Files.write(oauthPublicKeyPath, List.of(pemOAuthPublicKey));
    }

    @AfterAll
    static void tearDownKey() throws IOException {
        Files.deleteIfExists(oauthPublicKeyPath);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.public-key-location", () -> "file:" + oauthPublicKeyPath.toAbsolutePath());
        registry.add("application.security.monitoring.dpop-resource-server-enabled", () -> "true");
        registry.add("application.security.monitoring.oauth-resource-server-enabled", () -> "true");
        // The test profile's application.yml replaces the main one, so expose the endpoint under test.
        registry.add("management.endpoints.web.exposure.include", () -> "health,info");
    }

    private static String createDPoPBoundAccessToken() throws Exception {
        var jti = UUID.randomUUID().toString();
        var now = new Date();
        var jwtClaims = new JWTClaimsSet.Builder()
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 60_000))
                .jwtID(jti)
                .claim("cnf", Map.of("jkt", businessIssuerKey.toPublicJWK().computeThumbprint().toString()))
                .build();
        var jwsHeader = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(oauthKey.getKeyID()).build();
        var nimbusJwt = new SignedJWT(jwsHeader, jwtClaims);
        nimbusJwt.sign(new RSASSASigner(oauthKey));
        return nimbusJwt.serialize();
    }

    private static String createBearerToken() throws Exception {
        var now = new Date();
        var jwtClaims = new JWTClaimsSet.Builder()
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 60_000))
                .build();
        var jwsHeader = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(oauthKey.getKeyID()).build();
        var nimbusJwt = new SignedJWT(jwsHeader, jwtClaims);
        nimbusJwt.sign(new RSASSASigner(oauthKey));
        return nimbusJwt.serialize();
    }

    private static String createDPoPProof(String method, String httpUri, String accessToken) throws Exception {
        var jwtClaims = new JWTClaimsSet.Builder()
                .jwtID(UUID.randomUUID().toString())
                .issueTime(new Date())
                .claim("htm", method)
                .claim("htu", httpUri)
                .claim("ath", base64UrlSha256(accessToken))
                .build();
        var jwsHeader = new JWSHeader.Builder(JWSAlgorithm.ES256)
                .jwk(businessIssuerKey.toPublicJWK())
                .type(new JOSEObjectType("dpop+jwt"))
                .build();
        var signedJwt = new SignedJWT(jwsHeader, jwtClaims);
        signedJwt.sign(new ECDSASigner(businessIssuerKey));
        return signedJwt.serialize();
    }

    private static String base64UrlSha256(String value) throws NoSuchAlgorithmException {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void testMonitoringEndpoint_whenDPoPAuthorized() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + INFO_ENDPOINT, accessToken);
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isOk());
    }

    @Test
    void testMonitoringEndpoint_whenDPoPProofMissing() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "DPoP " + accessToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testMonitoringEndpoint_whenDPoPProofHasWrongAth() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var otherToken = createDPoPBoundAccessToken();
        // ath is computed over a different access token than the one presented
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + INFO_ENDPOINT, otherToken);
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testMonitoringEndpoint_whenDPoPProofHasWrongHtu() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + "/actuator/health", accessToken);
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testMonitoringEndpoint_whenAccessTokenNotDPoPBound() throws Exception {
        var accessToken = createBearerToken(); // no cnf.jkt claim
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + INFO_ENDPOINT, accessToken);
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testMonitoringEndpoint_whenBearerStillAuthorized() throws Exception {
        var bearerToken = createBearerToken();
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "Bearer " + bearerToken))
                .andExpect(status().isOk());
    }

    @Test
    void testMonitoringEndpoint_whenUnauthorized() throws Exception {
        mvc.perform(get(INFO_ENDPOINT))
                .andExpect(status().isUnauthorized());
    }
}
