package ch.admin.bj.swiyu.verifier.infrastructure.web.oid4vp;

import ch.admin.bj.swiyu.tsbuilder.IdTsBuilder;
import ch.admin.bj.swiyu.tsbuilder.PvaTsBuilder;
import ch.admin.bj.swiyu.tsbuilder.VqPsBuilder;
import ch.admin.bj.swiyu.verifier.common.DcqlTestHelper;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.domain.management.ManagementRepository;
import ch.admin.bj.swiyu.verifier.domain.management.VerificationStatus;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlQuery;
import ch.admin.bj.swiyu.verifier.domain.vqps.Vqps;
import ch.admin.bj.swiyu.verifier.domain.vqps.VqpsRepository;
import ch.admin.bj.swiyu.verifier.service.oid4vp.test.mock.SDJWTCredentialMock;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementCacheService;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementValidator;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.SignedJWT;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Happy-path integration test verifying that Trust Protocol 2.0 trust statements
 * ({@code idTS} and {@code pvaTS}) are successfully injected into the OID4VP
 * {@code GET /oid4vp/api/request-object/{request_id}} response.
 *
 * <p>What is tested: the full Spring context is started, a real {@link Management} entity is
 * persisted in the PostgreSQL test container, and {@code GET request-object/{id}} is exercised
 * via MockMvc. The response body must contain a {@code verifier_info} array holding at least
 * one {@code idTS} and one {@code pvaTS} entry in {@code {"format":"jwt","data":"..."}} form.</p>
 *
 * <p>Boundary conditions:</p>
 * <ul>
 *   <li>The {@link TrustStatementCacheService} is replaced by a Mockito stub so that
 *       no real Trust Registry network call is made.</li>
 *   <li>The {@link TrustStatementValidator} is replaced by a no-op stub so that
 *       DID-document resolution and signature verification are bypassed.</li>
 *   <li>The Management entity's DCQL query requests {@code last_name} and {@code first_name}.
 *       The stubbed {@code pvaTS} JWT authorizes both fields so that field-matching selects it.</li>
 *   <li>The Management entity uses {@code jwtSecuredAuthorizationRequest = false} so that
 *       the response is plain JSON (not a signed JWT string), which can be inspected directly.</li>
 * </ul>
 *
 * <p>Expected result: HTTP 200 with a JSON body where
 * {@code verifier_info[*].data} contains two non-blank JWT strings.</p>
 */
@Slf4j
@TestPropertySource(properties = {
        "swiyu.trust-registry.api-url=https://trust-registry.example.ch",
        "swiyu.trust-registry.max-cache-size=100",
        "swiyu.trust-registry.clock-skew-buffer-seconds=0",
        "swiyu.trust-registry.max-cache-ttl-seconds=3600"
})
class VerificationControllerTrustStatementIT extends AbstractVerificationControllerIT {

    /**
     * A well-formed {@code kid} matching the Trust Registry DID pattern required by
     * the {@code swiyu-ts-builder} validation (did:webvh with SCID + key fragment).
     */
    private static final String TRUST_REGISTRY_KID =
            "did:webvh:QmYyQSo1c1Ym7orWxLYvCrzRLZad5ZxQ8HkBLyEE4RRAA1:identifier.admin.ch:api:v1:did#assert-key-01";

    /**
     * The issuer DID as configured in the test {@code application.yml}
     * ({@code application.issuer-id=did:webvh:example}).
     */
    private static final String VERIFIER_DID = "did:example:12345";

    /**
     * A syntactically valid subject DID used as the {@code sub} claim of the Trust Statements.
     */
    private static final String VERIFIER_SUBJECT_DID =
            "did:webvh:QmYyQSo1c1Ym7orWxLYvCrzRLZad5ZxQ8HkBLyEE4RRBB1:identifier.admin.ch:api:v1:did";

    private static final UUID REQUEST_ID = UUID.fromString("aabbccdd-aabb-aabb-aabb-aabbccdd0001");
    private static final UUID REQUEST_ID_WITH_VQPS = UUID.fromString("aabbccdd-aabb-aabb-aabb-aabbccdd0002");
    private static final UUID REQUEST_ID_WITH_EXPIRED_VQPS = UUID.fromString("aabbccdd-aabb-aabb-aabb-aabbccdd0003");
    private static final UUID REQUEST_ID_WITH_INVALID_VQPS = UUID.fromString("aabbccdd-aabb-aabb-aabb-aabbccdd0004");
    private static final String VQPS_QUERY_HASH = "test-query-hash-abc123";
    private static final String VQPS_EXPIRED_HASH = "test-query-hash-expired";
    private static final String VQPS_INVALID_HASH = "test-query-hash-invalid";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ManagementRepository managementRepository;

    @Autowired
    private VqpsRepository vqpsRepository;

    /**
     * Replaces the real Caffeine-backed cache so that trust statements are returned
     * directly without any Trust Registry network call.
     */
    @MockitoBean
    private TrustStatementCacheService trustStatementCacheService;

    /**
     * Replaces the DID-JWT validator so that signature verification always succeeds
     * without resolving a DID Document from the network.
     */
    @MockitoBean
    private TrustStatementValidator trustStatementValidator;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();

        // DCQL query requesting last_name and first_name – both covered by the pvaTS stub below
        String dcqlJson = """
                {
                  "credentials": [{
                    "id": "cred1",
                    "format": "%s",
                    "meta": { "vct_values": ["https://example.com/vct/v1"] },
                    "claims": [
                      {"path": ["last_name"]},
                      {"path": ["first_name"]}
                    ]
                  }]
                }
                """.formatted(DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT);

        managementRepository.save(Management.builder()
                .id(REQUEST_ID)
                .state(VerificationStatus.PENDING)
                .jwtSecuredAuthorizationRequest(true)
                .expirationInSeconds(86400)
                .expiresAt(4070908800000L)
                .acceptedIssuerDids(List.of(SDJWTCredentialMock.DEFAULT_ISSUER_ID))
                .dcqlQuery(objectMapper.readValue(dcqlJson, DcqlQuery.class))
                .build());
    }

    @AfterEach
    void cleanup() {
        managementRepository.deleteById(REQUEST_ID);
        managementRepository.findById(REQUEST_ID_WITH_VQPS).ifPresent(m -> managementRepository.deleteById(REQUEST_ID_WITH_VQPS));
        managementRepository.findById(REQUEST_ID_WITH_EXPIRED_VQPS).ifPresent(m -> managementRepository.deleteById(REQUEST_ID_WITH_EXPIRED_VQPS));
        managementRepository.findById(REQUEST_ID_WITH_INVALID_VQPS).ifPresent(m -> managementRepository.deleteById(REQUEST_ID_WITH_INVALID_VQPS));
        vqpsRepository.deleteAll();
    }

    /**
     * Verifies the happy path: both {@code idTS} and {@code pvaTS} are present in
     * {@code verifier_info} of the signed JWT-Secured Authorization Request.
     *
     * <p>The response is a compact-serialized signed JWT (Content-Type:
     * {@code application/oauth-authz-req+jwt}). The JWT payload is parsed without
     * signature verification; the {@code verifier_info} claim must contain exactly
     * two entries in {@code {"format":"jwt","data":"..."}} form.</p>
     *
     * @throws Exception if MockMvc or JWT operations fail
     */
    @Test
    void givenIdTsAndPvaTs_whenGetRequestObject_thenVerifierInfoContainsBothTrustStatements()
            throws Exception {

        // --- arrange: build JWTs with ephemeral key ---
        ECKey ecKey = new ECKeyGenerator(Curve.P_256).generate();
        String idTsJwt = buildSignedIdTsJwt(ecKey);
        String pvaTsJwt = buildSignedPvaTsJwt(ecKey, List.of("last_name", "first_name"));

        // --- arrange: stub cache & validator ---
        when(trustStatementCacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTsJwt);
        when(trustStatementCacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(pvaTsJwt));
        doNothing().when(trustStatementValidator).validateSignature(anyString());

        // --- act ---
        String responseJwtString = mockMvc.perform(get("/oid4vp/api/request-object/" + REQUEST_ID)
                        .accept("application/oauth-authz-req+jwt"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // --- assert: parse JWT payload without signature verification ---
        SignedJWT responseJwt = SignedJWT.parse(responseJwtString);
        List<Map<String, Object>> verifierInfo = (List<Map<String, Object>>)
                responseJwt.getJWTClaimsSet().getClaim("verifier_info");

        log.info("[DEMO] Full JWT payload:\n{}", responseJwt.getJWTClaimsSet().toJSONObject());
        log.info("[DEMO] verifier_info: {}", verifierInfo);

        assertThat(verifierInfo)
                .isNotNull()
                .hasSize(2)
                .allSatisfy(entry -> {
                    assertThat(entry.get("format")).isEqualTo("jwt");
                    assertThat((String) entry.get("data")).isNotBlank().isIn(List.of(idTsJwt, pvaTsJwt));
                });
    }

    /**
     * Happy path with vqPS: verifies that when a {@link Management} entity carries a
     * {@code vqpsQueryHash} referencing a persisted {@link Vqps} entry, the vqPS JWT is
     * included as a third entry in {@code verifier_info} alongside {@code idTS} and {@code pvaTS},
     * while the complete {@code dcql_query} is still sent to the wallet.
     *
     * <p>Boundary conditions:</p>
     * <ul>
     *   <li>A {@link Vqps} row is pre-seeded in the DB with a known hash and a valid (non-expired) JWT.</li>
     *   <li>The {@link Management} entity references that hash via {@code vqpsQueryHash}.</li>
     *   <li>{@link TrustStatementValidator#validateSignature} is stubbed to always succeed
     *       so that the vqPS re-validation inside {@code injectVqPs} passes.</li>
     * </ul>
     *
     * <p>Expected result: HTTP 200, JWT payload's {@code verifier_info} has exactly 3 entries –
     * one idTS, one pvaTS, and one vqPS – all in {@code {"format":"jwt","data":"..."}} form.
     * The {@code dcql_query} is present and no OAuth2 {@code scope} is sent.</p>
     *
     * @throws Exception if MockMvc or JWT operations fail
     */
    @Test
    void givenIdTsAndPvaTsAndVqps_whenGetRequestObject_thenVerifierInfoContainsAllThreeTrustStatements()
            throws Exception {

        // --- arrange: build trust statement JWTs ---
        ECKey ecKey = new ECKeyGenerator(Curve.P_256).generate();
        String idTsJwt = buildSignedIdTsJwt(ecKey);
        String pvaTsJwt = buildSignedPvaTsJwt(ecKey, List.of("last_name", "first_name"));

        // --- arrange: build vqPS JWT and persist it in DB ---
        String vqpsJwt = buildSignedVqpsJwt("com.example.test_scope", Instant.now().plus(30, ChronoUnit.DAYS));
        vqpsRepository.save(Vqps.builder()
                .queryHash(VQPS_QUERY_HASH)
                .scope("com.example.test_scope")
                .jwt(vqpsJwt)
                .expiresAt(Instant.now().plus(30, ChronoUnit.DAYS).getEpochSecond())
                .build());

        // --- arrange: persist Management entity referencing the vqPS hash ---
        ObjectMapper objectMapper = new ObjectMapper();
        String dcqlJson = """
                {
                  "credentials": [{
                    "id": "cred1",
                    "format": "%s",
                    "meta": { "vct_values": ["https://example.com/vct/v1"] },
                    "claims": [
                      {"path": ["last_name"]},
                      {"path": ["first_name"]}
                    ]
                  }]
                }
                """.formatted(DcqlTestHelper.VC_SD_JWT_CREDENTIAL_FORMAT);

        managementRepository.save(Management.builder()
                .id(REQUEST_ID_WITH_VQPS)
                .state(VerificationStatus.PENDING)
                .jwtSecuredAuthorizationRequest(true)
                .expirationInSeconds(86400)
                .expiresAt(4070908800000L)
                .acceptedIssuerDids(List.of(SDJWTCredentialMock.DEFAULT_ISSUER_ID))
                .dcqlQuery(objectMapper.readValue(dcqlJson, DcqlQuery.class))
                .vqpsQueryHash(VQPS_QUERY_HASH)
                .build());

        // --- arrange: stub cache & validator ---
        when(trustStatementCacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTsJwt);
        when(trustStatementCacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(pvaTsJwt));
        doNothing().when(trustStatementValidator).validateSignature(anyString());

        // --- act ---
        String responseJwtString = mockMvc.perform(get("/oid4vp/api/request-object/" + REQUEST_ID_WITH_VQPS)
                        .accept("application/oauth-authz-req+jwt"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // --- assert ---
        SignedJWT responseJwt = SignedJWT.parse(responseJwtString);
        List<Map<String, Object>> verifierInfo = (List<Map<String, Object>>)
                responseJwt.getJWTClaimsSet().getClaim("verifier_info");

        log.info("[DEMO] Full JWT payload with vqPS:\n{}", responseJwt.getJWTClaimsSet().toJSONObject());
        log.info("[DEMO] verifier_info (3 entries expected): {}", verifierInfo);

        assertThat(verifierInfo)
                .isNotNull()
                .hasSize(3)
                .allSatisfy(entry -> {
                    assertThat(entry.get("format")).isEqualTo("jwt");
                    assertThat((String) entry.get("data")).isNotBlank();
                });

        var dataClaims = verifierInfo.stream().map(e -> (String) e.get("data")).toList();
        assertThat(dataClaims).containsExactlyInAnyOrder(idTsJwt, pvaTsJwt, vqpsJwt);

        assertThat(responseJwt.getJWTClaimsSet().getStringClaim("scope"))
                .as("scope must not be sent when a vqPS is injected")
                .isNull();
        var dcqlQuery = (Map<String, Object>) responseJwt.getJWTClaimsSet().getClaim("dcql_query");
        assertThat(dcqlQuery)
                .as("the complete dcql_query must always be present, even when a vqPS is injected")
                .containsKey("credentials");
    }

    /**
     * Verifies that when the persisted vqPS is expired, it is skipped but the complete
     * {@code dcql_query} is still sent to the wallet.
     *
     * <p>Boundary conditions:</p>
     * <ul>
     *   <li>A {@link Vqps} row is pre-seeded in the DB with a known hash but an expired JWT (exp in the past).</li>
     *   <li>The {@link Management} entity references that hash via {@code vqpsQueryHash}.</li>
     *   <li>{@link TrustStatementValidator#validateSignature} is stubbed to always succeed.</li>
     * </ul>
     *
     * <p>Expected result: HTTP 200, JWT payload's {@code verifier_info} has exactly 2 entries –
     * one idTS and one pvaTS (no vqPS). The {@code dcql_query} is present and no OAuth2 {@code scope} is sent.</p>
     *
     * @throws Exception if MockMvc or JWT operations fail
     */
    @Test
    void givenIdTsAndPvaTsAndExpiredVqps_whenGetRequestObject_thenVerifierInfoContainsOnlyIdTsAndPvaTs()
            throws Exception {

        // --- arrange: build trust statement JWTs ---
        ECKey ecKey = new ECKeyGenerator(Curve.P_256).generate();
        String idTsJwt = buildSignedIdTsJwt(ecKey);
        String pvaTsJwt = buildSignedPvaTsJwt(ecKey, List.of("last_name", "first_name"));

        // --- arrange: build EXPIRED vqPS JWT and persist it in DB ---
        // Use past dates for both notBefore and expiresAt, but keep notBefore < expiresAt
        Instant pastNotBefore = Instant.now().minus(2, ChronoUnit.DAYS);
        Instant pastExpiresAt = Instant.now().minus(1, ChronoUnit.DAYS);
        String expiredVqpsJwt = buildSignedVqpsJwtWithDates("com.example.test_scope", pastNotBefore, pastExpiresAt);
        vqpsRepository.save(Vqps.builder()
                .queryHash(VQPS_EXPIRED_HASH)
                .scope("com.example.test_scope")
                .jwt(expiredVqpsJwt)
                .expiresAt(pastExpiresAt.getEpochSecond())
                .build());

        // --- arrange: persist Management entity referencing the expired vqPS hash ---
        ObjectMapper objectMapper = new ObjectMapper();
        String dcqlJson = """
                {
                  "credentials": [{
                    "id": "cred1",
                    "format": "%s",
                    "meta": { "vct_values": ["https://example.com/vct/v1"] },
                    "claims": [
                      {"path": ["last_name"]},
                      {"path": ["first_name"]}
                    ]
                  }]
                }
                """.formatted(DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT);

        managementRepository.save(Management.builder()
                .id(REQUEST_ID_WITH_EXPIRED_VQPS)
                .state(VerificationStatus.PENDING)
                .jwtSecuredAuthorizationRequest(true)
                .expirationInSeconds(86400)
                .expiresAt(4070908800000L)
                .acceptedIssuerDids(List.of(SDJWTCredentialMock.DEFAULT_ISSUER_ID))
                .dcqlQuery(objectMapper.readValue(dcqlJson, DcqlQuery.class))
                .vqpsQueryHash(VQPS_EXPIRED_HASH)
                .build());

        // --- arrange: stub cache & validator ---
        when(trustStatementCacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTsJwt);
        when(trustStatementCacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(pvaTsJwt));
        doNothing().when(trustStatementValidator).validateSignature(anyString());

        // --- act ---
        String responseJwtString = mockMvc.perform(get("/oid4vp/api/request-object/" + REQUEST_ID_WITH_EXPIRED_VQPS)
                        .accept("application/oauth-authz-req+jwt"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // --- assert ---
        SignedJWT responseJwt = SignedJWT.parse(responseJwtString);
        List<Map<String, Object>> verifierInfo = (List<Map<String, Object>>)
                responseJwt.getJWTClaimsSet().getClaim("verifier_info");

        log.info("[DEMO] verifier_info with expired vqPS (2 entries expected): {}", verifierInfo);

        assertThat(verifierInfo)
                .isNotNull()
                .hasSize(2)
                .allSatisfy(entry -> {
                    assertThat(entry.get("format")).isEqualTo("jwt");
                    assertThat((String) entry.get("data")).isNotBlank();
                });

        var dataClaims = verifierInfo.stream().map(e -> (String) e.get("data")).toList();
        assertThat(dataClaims).containsExactlyInAnyOrder(idTsJwt, pvaTsJwt);

        assertThat(responseJwt.getJWTClaimsSet().getStringClaim("scope"))
                .as("scope must not be sent when a vqPS is expired")
                .isNull();
        var dcqlQuery = (Map<String, Object>) responseJwt.getJWTClaimsSet().getClaim("dcql_query");
        assertThat(dcqlQuery)
                .as("the complete dcql_query must always be present, even when vqPS is expired")
                .containsKey("credentials");
    }

    /**
     * Verifies that when the persisted vqPS has an invalid signature, it is skipped but the complete
     * {@code dcql_query} is still sent to the wallet.
     *
     * <p>Boundary conditions:</p>
     * <ul>
     *   <li>A {@link Vqps} row is pre-seeded in the DB with a known hash and a JWT signed with a different key.</li>
     *   <li>The {@link Management} entity references that hash via {@code vqpsQueryHash}.</li>
     *   <li>{@link TrustStatementValidator#validateSignature} is stubbed to succeed for idTS/pvaTS but fail for the vqPS JWT.</li>
     * </ul>
     *
     * <p>Expected result: HTTP 200, JWT payload's {@code verifier_info} has exactly 2 entries –
     * one idTS and one pvaTS (no vqPS). The {@code dcql_query} is present and no OAuth2 {@code scope} is sent.</p>
     *
     * @throws Exception if MockMvc or JWT operations fail
     */
    @Test
    void givenIdTsAndPvaTsAndInvalidVqps_whenGetRequestObject_thenVerifierInfoContainsOnlyIdTsAndPvaTs()
            throws Exception {

        // --- arrange: build trust statement JWTs with one key ---
        ECKey ecKey = new ECKeyGenerator(Curve.P_256).generate();
        String idTsJwt = buildSignedIdTsJwt(ecKey);
        String pvaTsJwt = buildSignedPvaTsJwt(ecKey, List.of("last_name", "first_name"));

        // --- arrange: build vqPS JWT with a DIFFERENT key (signature will fail validation) ---
        ECKey otherKey = new ECKeyGenerator(Curve.P_256).keyID("other-key").generate();
        String invalidVqpsJwt = buildSignedVqpsJwtWithKey("com.example.test_scope",
                Instant.now().plus(30, ChronoUnit.DAYS), otherKey);
        vqpsRepository.save(Vqps.builder()
                .queryHash(VQPS_INVALID_HASH)
                .scope("com.example.test_scope")
                .jwt(invalidVqpsJwt)
                .expiresAt(Instant.now().plus(30, ChronoUnit.DAYS).getEpochSecond())
                .build());

        // --- arrange: persist Management entity referencing the invalid vqPS hash ---
        ObjectMapper objectMapper = new ObjectMapper();
        String dcqlJson = """
                {
                  "credentials": [{
                    "id": "cred1",
                    "format": "%s",
                    "meta": { "vct_values": ["https://example.com/vct/v1"] },
                    "claims": [
                      {"path": ["last_name"]},
                      {"path": ["first_name"]}
                    ]
                  }]
                }
                """.formatted(DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT);

        managementRepository.save(Management.builder()
                .id(REQUEST_ID_WITH_INVALID_VQPS)
                .state(VerificationStatus.PENDING)
                .jwtSecuredAuthorizationRequest(true)
                .expirationInSeconds(86400)
                .expiresAt(4070908800000L)
                .acceptedIssuerDids(List.of(SDJWTCredentialMock.DEFAULT_ISSUER_ID))
                .dcqlQuery(objectMapper.readValue(dcqlJson, DcqlQuery.class))
                .vqpsQueryHash(VQPS_INVALID_HASH)
                .build());

        // --- arrange: stub cache ---
        when(trustStatementCacheService.getIdentityTrustStatement(VERIFIER_DID)).thenReturn(idTsJwt);
        when(trustStatementCacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID))
                .thenReturn(List.of(pvaTsJwt));

        // --- arrange: stub validator to succeed for idTS/pvaTS (signed with ecKey) but fail for vqPS (signed with otherKey) ---
        doNothing().when(trustStatementValidator).validateSignature(eq(idTsJwt));
        doNothing().when(trustStatementValidator).validateSignature(eq(pvaTsJwt));
        doThrow(new ch.admin.bj.swiyu.jwtvalidator.JwtValidatorException("vqPS signature verification failed"))
                .when(trustStatementValidator).validateSignature(eq(invalidVqpsJwt));

        // --- act ---
        String responseJwtString = mockMvc.perform(get("/oid4vp/api/request-object/" + REQUEST_ID_WITH_INVALID_VQPS)
                        .accept("application/oauth-authz-req+jwt"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // --- assert ---
        SignedJWT responseJwt = SignedJWT.parse(responseJwtString);
        List<Map<String, Object>> verifierInfo = (List<Map<String, Object>>)
                responseJwt.getJWTClaimsSet().getClaim("verifier_info");

        log.info("[DEMO] verifier_info with invalid vqPS (2 entries expected): {}", verifierInfo);

        assertThat(verifierInfo)
                .isNotNull()
                .hasSize(2)
                .allSatisfy(entry -> {
                    assertThat(entry.get("format")).isEqualTo("jwt");
                    assertThat((String) entry.get("data")).isNotBlank();
                });

        var dataClaims = verifierInfo.stream().map(e -> (String) e.get("data")).toList();
        assertThat(dataClaims).containsExactlyInAnyOrder(idTsJwt, pvaTsJwt);

        assertThat(responseJwt.getJWTClaimsSet().getStringClaim("scope"))
                .as("scope must not be sent when a vqPS signature is invalid")
                .isNull();
        var dcqlQuery = (Map<String, Object>) responseJwt.getJWTClaimsSet().getClaim("dcql_query");
        assertThat(dcqlQuery)
                .as("the complete dcql_query must always be present, even when vqPS signature is invalid")
                .containsKey("credentials");
    }

    // --- helpers ---

    /**
     * Builds a vqPS JWT using the provided signing key (instead of generating a new one).
     * Used to create a vqPS with a known-invalid signature for testing.
     */
    private String buildSignedVqpsJwtWithKey(String scope, Instant expiresAt, ECKey ecKey) throws Exception {
        Map<String, Object> dcqlQuery = Map.of(
                "credentials", List.of(Map.of(
                        "id", "cred1",
                        "format", DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT,
                        "meta", Map.of("vct_values", List.of("https://example.com/vct/v1")),
                        "claims", List.of(
                                Map.of("path", List.of("last_name")),
                                Map.of("path", List.of("first_name"))
                        )
                ))
        );

        SignedJWT vqpsJwt = new VqPsBuilder()
                .withKid(TRUST_REGISTRY_KID)
                .withSubject(VERIFIER_SUBJECT_DID)
                .withValidity(Instant.now(), expiresAt)
                .withJti(UUID.randomUUID().toString())
                .addPurposeName("Test Verification", "en")
                .addPurposeName("Testverifikation", "de-CH")
                .addPurposeDesc("This is a test verification.", "en")
                .addPurposeDesc("Dies ist eine Testverifikation.", "de-CH")
                .withRequest(scope, dcqlQuery)
                .build();

        vqpsJwt.sign(new ECDSASigner(ecKey));
        return vqpsJwt.serialize();
    }

    /**
     * Builds a signed {@code idTS} JWT using the given EC key.
     *
     * @param ecKey the signing key
     * @return compact-serialized signed idTS JWT
     */
    private String buildSignedIdTsJwt(ECKey ecKey) throws Exception {
        Instant now = Instant.now();
        SignedJWT idTs = new IdTsBuilder()
                .withKid(TRUST_REGISTRY_KID)
                .withSubject(VERIFIER_SUBJECT_DID)
                .withValidity(now, now.plus(1, ChronoUnit.DAYS))
                .withStatus(1, "https://status.example.ch/list/1")
                .addEntityName("Test Issuer AG")
                .withIsStateActor(false)
                .addRegistryId("UID", "CHE-000.000.000")
                .build();
        idTs.sign(new ECDSASigner(ecKey));
        return idTs.serialize();
    }

    /**
     * Builds a signed {@code pvaTS} JWT authorizing the given fields.
     *
     * @param ecKey            the signing key
     * @param authorizedFields the list of field names the pvaTS covers
     * @return compact-serialized signed pvaTS JWT
     */
    private String buildSignedPvaTsJwt(ECKey ecKey, List<String> authorizedFields) throws Exception {
        Instant now = Instant.now();
        SignedJWT pvaTs = new PvaTsBuilder()
                .withKid(TRUST_REGISTRY_KID)
                .withSubject(VERIFIER_SUBJECT_DID)
                .withValidity(now, now.plus(365, ChronoUnit.DAYS))
                .withStatus(7, "https://status.example.ch/list/1")
                .withJti("550e8400-e29b-41d4-a716-446655440000")
                .withAuthorizedFields(authorizedFields)
                .build();
        pvaTs.sign(new ECDSASigner(ecKey));
        return pvaTs.serialize();
    }

    /**
     * Builds a proper vqPS JWT using {@link VqPsBuilder} – ensures the correct
     * {@code typ} header and all mandatory claims ({@code purpose_name},
     * {@code purpose_description}, {@code request}) are set as per the TP2.0 spec.
     *
     * @param scope     the scope embedded in the {@code request} claim
     * @param expiresAt expiry timestamp
     * @return compact-serialized signed vqPS JWT
     */
    private String buildSignedVqpsJwt(String scope, Instant expiresAt) throws Exception {
        return buildSignedVqpsJwtWithDates(scope, Instant.now(), expiresAt);
    }

    private String buildSignedVqpsJwtWithDates(String scope, Instant notBefore, Instant expiresAt) throws Exception {
        var ecKey = new ECKeyGenerator(Curve.P_256).keyID("test-vqps-key").generate();

        Map<String, Object> dcqlQuery = Map.of(
                "credentials", List.of(Map.of(
                        "id", "cred1",
                        "format", DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT,
                        "meta", Map.of("vct_values", List.of("https://example.com/vct/v1")),
                        "claims", List.of(
                                Map.of("path", List.of("last_name")),
                                Map.of("path", List.of("first_name"))
                        )
                ))
        );

        SignedJWT vqpsJwt = new VqPsBuilder()
                .withKid(TRUST_REGISTRY_KID)
                .withSubject(VERIFIER_SUBJECT_DID)
                .withValidity(notBefore, expiresAt)
                .withJti(UUID.randomUUID().toString())
                .addPurposeName("Test Verification", "en")
                .addPurposeName("Testverifikation", "de-CH")
                .addPurposeDesc("This is a test verification.", "en")
                .addPurposeDesc("Dies ist eine Testverifikation.", "de-CH")
                .withRequest(scope, dcqlQuery)
                .build();

        vqpsJwt.sign(new ECDSASigner(ecKey));
        return vqpsJwt.serialize();
    }
}
