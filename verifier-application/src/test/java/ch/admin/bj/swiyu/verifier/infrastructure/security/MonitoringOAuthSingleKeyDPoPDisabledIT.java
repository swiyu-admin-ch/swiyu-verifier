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
 * With application.security.monitoring.dpop-resource-server-enabled=false, the monitoring (actuator)
 * API must only accept Bearer tokens and reject requests authenticating with the DPoP scheme.
 */
@SpringBootTest()
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgreSQLContainerInitializer.class)
class MonitoringOAuthSingleKeyDPoPDisabledIT {
    static final String INFO_ENDPOINT = "/actuator/info";
    static final String MOCK_MVC_BASE_URL = "http://localhost";
    static RSAKey rsaKey;
    static ECKey holderKey;
    static Path publicKeyPath = Path.of("target/test/public-key-monitoring-dpop-disabled.pem");

    @Autowired
    private MockMvc mvc;

    @BeforeAll
    static void setupKey() throws Exception {
        rsaKey = new RSAKeyGenerator(2048).generate();
        holderKey = new ECKeyGenerator(Curve.P_256).generate();
        String base64Encoded = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(rsaKey.toRSAPublicKey().getEncoded());
        String pem = "-----BEGIN PUBLIC KEY-----\n" + base64Encoded + "\n-----END PUBLIC KEY-----";
        Files.createDirectories(publicKeyPath.getParent());
        Files.createFile(publicKeyPath);
        Files.write(publicKeyPath, List.of(pem));
    }

    @AfterAll
    static void tearDownKey() throws IOException {
        Files.deleteIfExists(publicKeyPath);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.public-key-location", () -> "file:" + publicKeyPath.toAbsolutePath());
        registry.add("application.security.monitoring.dpop-resource-server-enabled", () -> "false");
        registry.add("application.security.monitoring.oauth-resource-server-enabled", () -> "true");
        // The test profile's application.yml replaces the main one, so expose the endpoint under test.
        registry.add("management.endpoints.web.exposure.include", () -> "health,info");
    }

    private static String createDPoPBoundAccessToken() throws Exception {
        var now = new Date();
        var jwtClaims = new JWTClaimsSet.Builder()
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 60_000))
                .claim("cnf", Map.of("jkt", holderKey.toPublicJWK().computeThumbprint().toString()))
                .build();
        var jwsHeader = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build();
        var nimbusJwt = new SignedJWT(jwsHeader, jwtClaims);
        nimbusJwt.sign(new RSASSASigner(rsaKey));
        return nimbusJwt.serialize();
    }

    private static String createBearerToken() throws Exception {
        var now = new Date();
        var jwtClaims = new JWTClaimsSet.Builder()
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 60_000))
                .build();
        var jwsHeader = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build();
        var nimbusJwt = new SignedJWT(jwsHeader, jwtClaims);
        nimbusJwt.sign(new RSASSASigner(rsaKey));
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
                .jwk(holderKey.toPublicJWK())
                .type(new JOSEObjectType("dpop+jwt"))
                .build();
        var signedJwt = new SignedJWT(jwsHeader, jwtClaims);
        signedJwt.sign(new ECDSASigner(holderKey));
        return signedJwt.serialize();
    }

    private static String base64UrlSha256(String value) throws NoSuchAlgorithmException {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void testMonitoringEndpoint_whenBearerAuthorized() throws Exception {
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "Bearer " + createBearerToken()))
                .andExpect(status().isOk());
    }

    @Test
    void testMonitoringEndpoint_whenDPoPRejected() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + INFO_ENDPOINT, accessToken);
        mvc.perform(get(INFO_ENDPOINT)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testMonitoringEndpoint_whenUnauthorized() throws Exception {
        mvc.perform(get(INFO_ENDPOINT))
                .andExpect(status().isUnauthorized());
    }
}
