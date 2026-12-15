package ch.admin.bj.swiyu.verifier.infrastructure.security;

import ch.admin.bj.swiyu.verifier.PostgreSQLContainerInitializer;
import ch.admin.bj.swiyu.verifier.dto.management.CreateVerificationManagementDto;
import ch.admin.bj.swiyu.verifier.dto.management.ResponseModeTypeDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlClaimDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlCredentialDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlCredentialMetaDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlQueryDto;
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
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests the management API resource server with DPoP-bound access tokens (RFC 9449).
 * DPoP support is enabled via the application.dpop-resource-server-enabled flag.
 * Tests the Verifier Management API endpoints (/management/api/verifications).
 */
@SpringBootTest()
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgreSQLContainerInitializer.class)
class OAuthSingleKeyDPoPIT {
    static final String MANAGEMENT_BASE_URL = "/management/api/verifications";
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
    static Path oauthPublicKeyPath = Path.of("target/test/public-key-dpop.pem");

    @Autowired
    private MockMvc mvc;

    @Autowired
    protected ObjectMapper objectMapper;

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
        registry.add("application.security.management.dpop-resource-server-enabled", () -> "true");
        registry.add("application.security.management.oauth-resource-server-enabled", () -> "true");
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

    private String createMinimalVerificationPayload() throws Exception {
        var metadata = new DcqlCredentialMetaDto(null, List.of("https://credentials.example.com/identity"), null);
        var claim = new DcqlClaimDto(null, List.of("given_name"), null);
        var credential = new DcqlCredentialDto(
                "identity_credential", "dc+sd-jwt", null, metadata, List.of(claim), null, true, null);
        var dcqlQuery = new DcqlQueryDto(List.of(credential), List.of());

        var requestDto = CreateVerificationManagementDto.builder()
                .responseMode(ResponseModeTypeDto.DIRECT_POST)
                .dcqlQuery(dcqlQuery)
                .build();

        return objectMapper.writeValueAsString(requestDto);
    }

    @Test
    void testManagementEndpoint_whenDPoPAuthorized() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var randomUUID = UUID.randomUUID();
        var uri = MANAGEMENT_BASE_URL + "/" + randomUUID;
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + uri, accessToken);
        mvc.perform(get(uri)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isNotFound());
    }

    @Test
    void testManagementEndpoint_whenDPoPProofMissing() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var randomUUID = UUID.randomUUID();
        mvc.perform(get(MANAGEMENT_BASE_URL + "/" + randomUUID)
                        .header("Authorization", "DPoP " + accessToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testManagementEndpoint_whenDPoPProofHasWrongAth() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var otherToken = createDPoPBoundAccessToken();
        var randomUUID = UUID.randomUUID();
        var uri = MANAGEMENT_BASE_URL + "/" + randomUUID;
        // ath is computed over a different access token than the one presented
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + uri, otherToken);
        mvc.perform(get(uri)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testManagementEndpoint_whenDPoPProofHasWrongHtu() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var randomUUID = UUID.randomUUID();
        var uri = MANAGEMENT_BASE_URL + "/" + randomUUID;
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + "/management/api/credentials/" + randomUUID, accessToken);
        mvc.perform(get(uri)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testManagementEndpoint_whenAccessTokenNotDPoPBound() throws Exception {
        var accessToken = createBearerToken(); // no cnf.jkt claim
        var randomUUID = UUID.randomUUID();
        var uri = MANAGEMENT_BASE_URL + "/" + randomUUID;
        var proof = createDPoPProof("GET", MOCK_MVC_BASE_URL + uri, accessToken);
        mvc.perform(get(uri)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void testManagementEndpoint_whenBearerStillAuthorized() throws Exception {
        var bearerToken = createBearerToken();
        var randomUUID = UUID.randomUUID();
        mvc.perform(get(MANAGEMENT_BASE_URL + "/" + randomUUID)
                        .header("Authorization", "Bearer " + bearerToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void testCreateVerification_whenDPoPAuthorized() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var uri = MANAGEMENT_BASE_URL;
        var proof = createDPoPProof("POST", MOCK_MVC_BASE_URL + uri, accessToken);
        var payload = createMinimalVerificationPayload();

        mvc.perform(post(uri)
                        .contentType("application/json")
                        .content(payload)
                        .header("Authorization", "DPoP " + accessToken)
                        .header("DPoP", proof))
                .andExpect(status().isOk());
    }

    @Test
    void testCreateVerification_whenDPoPProofMissing() throws Exception {
        var accessToken = createDPoPBoundAccessToken();
        var payload = createMinimalVerificationPayload();

        mvc.perform(post(MANAGEMENT_BASE_URL)
                        .contentType("application/json")
                        .content(payload)
                        .header("Authorization", "DPoP " + accessToken))
                .andExpect(status().isUnauthorized());
    }
}