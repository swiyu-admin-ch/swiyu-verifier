package ch.admin.bj.swiyu.verifier.service.trust;

import ch.admin.bj.swiyu.core.trust.client.api.Statements20Api;
import ch.admin.bj.swiyu.tsverifier.statement.StatementParser;
import ch.admin.bj.swiyu.tsverifier.statement.VerificationQueryPublicStatement;
import ch.admin.bj.swiyu.verifier.common.config.CacheProperties;
import ch.admin.bj.swiyu.verifier.common.config.TrustRegistryProperties;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementValidator.TrustStatementValidationResult;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link TrustStatementCacheService}, focusing on the 1:N pvaTS fetch,
 * caching, and TTL computation behaviour.
 */
class TrustStatementCacheServiceTest {

    private static final String VERIFIER_DID = "did:webvh:example.com:verifier";
    private static final String ISSUER_DID = "did:webvh:example.com:issuer";
    private static final byte[] HMAC_SECRET = new byte[32]; // all-zeros, sufficient for test JWTs

    private Statements20Api trustProtocol20Api;
    private TrustStatementCacheService cacheService;
    private TrustStatementValidator statementValidator;
    private StatementParser statementParser;

    @BeforeEach
    void setUp() {
        trustProtocol20Api = mock(Statements20Api.class);
        CacheMaintenanceService cacheMaintenanceService = mock(CacheMaintenanceService.class);
        CacheProperties cacheProperties = new CacheProperties();
        cacheProperties.setRequestBackoffSeconds(10);
        cacheProperties.setStatusListCacheTtlMs(100L);
        statementValidator = mock(TrustStatementValidator.class);
        TrustRegistryProperties properties = new TrustRegistryProperties();
        properties.setMaxCacheSize(100);
        properties.setClockSkewBufferSeconds(0);
        properties.setMaxCacheTtlSeconds(0); // no cap in tests
        properties.setVqpsExpiryBufferSeconds(0);
        statementParser = mock(StatementParser.class);
        when(statementParser.parse(anyString())).thenReturn(Optional.empty());

        cacheService = new TrustStatementCacheService(
                trustProtocol20Api,
                properties,
                cacheMaintenanceService,
                statementValidator,
                cacheProperties,
                statementParser
        );
        
        // By Default accept trust statements in these tests with 5 minutes TTL to allow debugging
        when(statementValidator.trustStatementValidityWindow(any())).thenReturn(new TrustStatementValidationResult(true, TimeUnit.MINUTES.toNanos(5)));
    }


    @Test
    void getIdentityTrustStatement_firstCall_fetchesFromApi() throws Exception {
        String jwt = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));
        when(trustProtocol20Api.getIdTS(eq(VERIFIER_DID)))
                .thenReturn(Mono.just(jwt));
        when(statementValidator.trustStatementValidityWindow(eq(jwt))).thenReturn(new TrustStatementValidationResult(true, 5L));
        var result = cacheService.getIdentityTrustStatement(VERIFIER_DID);

        assertThat(result).isEqualTo(jwt);
        verify(trustProtocol20Api, times(1)).getIdTS(any());
    }

    @Test
    void getIdentityTrustStatement_secondCall_usesCache() throws Exception {
        String jwt = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));
        when(trustProtocol20Api.getIdTS(any()))
                .thenReturn(Mono.just(jwt));
        when(statementValidator.trustStatementValidityWindow(eq(jwt)))
            .thenReturn(new TrustStatementValidationResult(true, TimeUnit.SECONDS.toNanos(5L)));

        cacheService.getIdentityTrustStatement(VERIFIER_DID);
        cacheService.getIdentityTrustStatement(VERIFIER_DID);

        // API must only be called once – second call hits the cache
        verify(trustProtocol20Api, times(1)).getIdTS(any());
    }

    @Test
    void getIdentityTrustStatement_secondCallWhen503_cacheIsNotUsed() {
        var numberOfCalls = 2;
        when(trustProtocol20Api.getIdTS(any()))
                .thenReturn(Mono.error(WebClientResponseException.create(503, "Service Unavailable", null, null, null)));

        for (int i = 0; i < numberOfCalls; i++) {
            cacheService.getIdentityTrustStatement(VERIFIER_DID);
        }

        // API must only be called once – second call hits the cache
        verify(trustProtocol20Api, times(numberOfCalls)).getIdTS(any());
    }

    @Test
    void getProtectedVerificationAuthorizationTrustStatements_whenApiReturnsMultipleJwts_thenAllAreCached() throws Exception {
        String jwt1 = buildJwt(List.of("personal_administrative_number"), Instant.now().plusSeconds(3600));
        String jwt2 = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));

        when(trustProtocol20Api.getNewestPvaTS(eq(VERIFIER_DID), isNull()))
                .thenReturn(Mono.just(List.of(jwt1, jwt2)));

        List<String> result = cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID);

        assertThat(result).hasSize(2).containsExactlyInAnyOrder(jwt1, jwt2);
        assertThat(cacheService.getPvaTsCache().estimatedSize())
            .as("The two statements are returned for the same did, only 1 entry should be made for the did")
            .isEqualTo(1);
    }

    @Test
    void getProtectedVerificationAuthorizationTrustStatements_whenApiReturnsEmpty_thenEmptyListReturned() {
        when(trustProtocol20Api.getNewestPvaTS(eq(VERIFIER_DID), isNull()))
                .thenReturn(Mono.just(List.of()));

        List<String> result = cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID);

        assertThat(result).isEmpty();
        assertThat(cacheService.getPvaTsCache().estimatedSize())
            .as("When no valid trust statement is found, but a return value is saved should be cached")
            .isEqualTo(1);
    }

    @Test
    void getProtectedVerificationAuthorizationTrustStatements_whenApiThrows_thenEmptyListReturned() {
        when(trustProtocol20Api.getNewestPvaTS(any(), any()))
                .thenReturn(Mono.error(new RuntimeException("connection refused")));

        List<String> result = cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID);

        assertThat(result).isEmpty();
        assertThat(cacheService.getPvaTsCache().estimatedSize())
            .as("When API error is detected, should not be cached")
            .isEqualTo(0);
    }

    @Test
    void getProtectedVerificationAuthorizationTrustStatements_whenCalledTwice_thenApiCalledOnce() throws Exception {
        String jwt = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));
        when(trustProtocol20Api.getNewestPvaTS(eq(VERIFIER_DID), isNull()))
                .thenReturn(Mono.just(List.of(jwt)));

        cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID);
        cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID);

        verify(trustProtocol20Api, times(1)).getNewestPvaTS(eq(VERIFIER_DID), isNull());
    }

    @Test
    void getVerificationQueryPublicStatement_whenJtiAndSubjectMatch_returnsCachedStatement() throws Exception {
        UUID jti = UUID.randomUUID();
        String jwt = "mockJwt";
        var vqPS = TrustTestUtils.createVQPS(VERIFIER_DID, jti, Instant.now().plusSeconds(3600), "com.example.age", Map.of());
        when(statementValidator.publicStatementValidityWindow(jwt, jti.toString())).thenReturn(new TrustStatementValidationResult(true, TimeUnit.SECONDS.toNanos(3600)));
        when(statementParser.parse(jwt)).thenReturn(Optional.of(vqPS));
        when(trustProtocol20Api.getVqPS(jti)).thenReturn(Mono.just(jwt));

        var first = cacheService.getVerificationQueryPublicStatement(jti, VERIFIER_DID, Instant.now());
        var second = cacheService.getVerificationQueryPublicStatement(jti, VERIFIER_DID, Instant.now());

        assertThat(first)
                .get()
                .extracting(ValidatedPublicStatement::getParsedStatement)
                .extracting(Optional::get)
                .extracting(VerificationQueryPublicStatement::getRequest)
                .extracting(VerificationQueryPublicStatement.VerificationRequestObject::getScope)
                .isEqualTo("com.example.age");
        verify(trustProtocol20Api, times(1)).getVqPS(jti);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void getVerificationQueryPublicStatement_whenSubjectDoesNotMatch_throws() throws Exception {
        UUID jti = UUID.randomUUID();
        String jwt = "mockJwt";
        var vqPS = TrustTestUtils.createVQPS("did:webvh:another-verifier", jti, Instant.now().plusSeconds(3600), "com.example.age", Map.of());
        when(trustProtocol20Api.getVqPS(jti)).thenReturn(Mono.just(jwt));
        when(statementValidator.publicStatementValidityWindow(jwt, jti.toString())).thenReturn(new TrustStatementValidationResult(true, 3600));
        when(statementParser.parse(jwt)).thenReturn(Optional.of(vqPS));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> cacheService.getVerificationQueryPublicStatement(jti, VERIFIER_DID, Instant.now()));
    }

    @Test
    void getVerificationQueryPublicStatement_whenExpiresBeforeRequiredDeadline_throws() throws Exception {
        UUID jti = UUID.randomUUID();
        String jwt = "mockJwt";
        var vqPS = TrustTestUtils.createVQPS(VERIFIER_DID, jti, Instant.now().plusSeconds(60), "com.example.age", Map.of());
        when(statementValidator.publicStatementValidityWindow(jwt, jti.toString())).thenReturn(new TrustStatementValidationResult(true, 3600));
        when(trustProtocol20Api.getVqPS(jti)).thenReturn(Mono.just(jwt));
        when(statementParser.parse(jwt)).thenReturn(Optional.of(vqPS));

        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> cacheService.getVerificationQueryPublicStatement(
                        jti, VERIFIER_DID, Instant.now().plusSeconds(120)));
    }

    @Test
    void getProtectedIssuanceAuthorizationTrustStatements_whenMultiplePiaTsAndSomeInvalid_thenOnlyValidOnesReturned()
            throws Exception {
        String validJwt1 = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));
        String invalidJwt = buildJwt(List.of("birth_date"), Instant.now().minusSeconds(60));
        String validJwt2 = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(7200));

        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of(validJwt1, invalidJwt, validJwt2)));
        when(statementValidator.trustStatementValidityWindow(eq(validJwt1)))
                .thenReturn(new TrustStatementValidationResult(true, TimeUnit.MINUTES.toNanos(5)));
        when(statementValidator.trustStatementValidityWindow(eq(invalidJwt)))
                .thenReturn(new TrustStatementValidationResult(false, 0));
        when(statementValidator.trustStatementValidityWindow(eq(validJwt2)))
                .thenReturn(new TrustStatementValidationResult(true, TimeUnit.MINUTES.toNanos(10)));

        List<String> result = cacheService.getProtectedIssuanceAuthorizationTrustStatements(ISSUER_DID);

        assertThat(result)
                .as("only the piaTS whose validity window is still open must be returned")
                .containsExactlyInAnyOrder(validJwt1, validJwt2)
                .doesNotContain(invalidJwt);
    }

    @Test
    void getProtectedIssuanceAuthorizationTrustStatements_whenAllPiaTsInvalid_thenEmptyListReturned() throws Exception {
        String invalidJwt1 = buildJwt(List.of("birth_date"), Instant.now().minusSeconds(60));
        String invalidJwt2 = buildJwt(List.of("age"), Instant.now().minusSeconds(120));

        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of(invalidJwt1, invalidJwt2)));
        when(statementValidator.trustStatementValidityWindow(eq(invalidJwt1)))
                .thenReturn(new TrustStatementValidationResult(false, 0));
        when(statementValidator.trustStatementValidityWindow(eq(invalidJwt2)))
                .thenReturn(new TrustStatementValidationResult(false, 0));

        List<String> result = cacheService.getProtectedIssuanceAuthorizationTrustStatements(ISSUER_DID);

        assertThat(result).isEmpty();
        assertThat(cacheService.getProtectedIssuanceAuthorizationTrustStatements(ISSUER_DID))
                .as("the empty list must be served from the negative cache instead of re-fetching")
                .isEmpty();
        verify(trustProtocol20Api, times(1)).getNewestPiaTS(eq(ISSUER_DID), isNull());
    }

    @Test
    void getProtectedIssuanceAuthorizationTrustStatements_whenApiReturnsEmptyPage_thenEmptyListReturned() {
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of()));

        List<String> result = cacheService.getProtectedIssuanceAuthorizationTrustStatements(ISSUER_DID);

        assertThat(result).isEmpty();
        assertThat(cacheService.getProtectedIssuanceAuthorizationTrustStatements(ISSUER_DID))
                .as("an empty page must be negatively cached so the registry is not spammed")
                .isEmpty();
        verify(trustProtocol20Api, times(1)).getNewestPiaTS(eq(ISSUER_DID), isNull());
    }

    @Test
    void getProtectedIssuanceAuthorizationTrustStatements_whenApiReturnsNoBody_thenEmptyListReturned() {
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.empty());

        List<String> result = cacheService.getProtectedIssuanceAuthorizationTrustStatements(ISSUER_DID);

        assertThat(result)
                .as("a missing response body must degrade gracefully to an empty list")
                .isEmpty();
    }

    @Test
    void invalidateAllTrustStatements_whenCalled_thenSubsequentFetchHitsApi() throws Exception {
        String jwt = buildJwt(List.of("birth_date"), Instant.now().plusSeconds(3600));
        when(trustProtocol20Api.getNewestPvaTS(eq(VERIFIER_DID), isNull()))
                .thenReturn(Mono.just(List.of(jwt)));

        cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID);
        assertThat(cacheService.getPvaTsCache().estimatedSize()).as("Cache should have 1 entry").isEqualTo(1);
        cacheService.invalidateAllTrustStatements(VERIFIER_DID);
        assertThat(cacheService.getPvaTsCache().estimatedSize()).as("Cache should be emptied").isEqualTo(0);
        cacheService.getProtectedVerificationAuthorizationTrustStatements(VERIFIER_DID);
        assertThat(cacheService.getPvaTsCache().estimatedSize()).as("Cache should have again 1 entry").isEqualTo(1);

        verify(trustProtocol20Api, times(2)).getNewestPvaTS(eq(VERIFIER_DID), isNull());
    }

    /**
     * Verifies that {@link TrustStatementCacheService#getAllIssuanceStatementsFor(String)}
     * correctly aggregates the results of the four Trust Registry calls:
     *
     * <p>The test mocks each API call to return a known value, invokes the service method,
     * and asserts that the returned list contains exactly those five JWT strings (order is not
     * important). It also verifies that each API method is invoked exactly once, ensuring that
     * the service does not perform extra network calls.</p>
     */
   @Test
    void getAllIssuanceStatementsFor_whenAllProvided_thenSuccess() {
        // --- arrange ---------------------------------------------------------
        String idTsJwt   = "idTS-jwt";
        String piTlsJwt  = "piTLS-jwt";
        String ncTlsJwt  = "ncTLS-jwt";

        // stub the four API calls used by getAllIssuanceStatementsFor
        when(trustProtocol20Api.getIdTS(anyString())).thenReturn(Mono.just(idTsJwt));
        when(trustProtocol20Api.getActivePiTLS()).thenReturn(Mono.just(piTlsJwt));
        when(trustProtocol20Api.getActiveNcTLS()).thenReturn(Mono.just(ncTlsJwt));
        when(trustProtocol20Api.getNewestPiaTS(eq(VERIFIER_DID), isNull()))
                .thenReturn(Mono.just(List.of("piaTS-1", "piaTS-2")));

        // --- act -------------------------------------------------------------
        List<String> statements = cacheService.getAllIssuanceStatementsFor(VERIFIER_DID);

        // --- assert ----------------------------------------------------------
        // we expect the three single‑value JWTs plus the two PIA‑TS entries
        assertThat(statements)
                .hasSize(5)
                .containsExactlyInAnyOrder(idTsJwt, piTlsJwt, ncTlsJwt, "piaTS-1", "piaTS-2");

        // verify that each API method has been called exactly once
        verify(trustProtocol20Api, times(1)).getIdTS(eq(VERIFIER_DID));
        verify(trustProtocol20Api, times(1)).getActivePiTLS();
        verify(trustProtocol20Api, times(1)).getActiveNcTLS();
        verify(trustProtocol20Api, times(1)).getNewestPiaTS(eq(VERIFIER_DID), isNull());
    }

    /**
     * Verifies that the Trust Registry exposes exactly one {@code idTS} per issuer and that
     * the valid statement is handed to the issuer trust evaluation exactly once. The
     * {@code viTM} is derived from this single statement.
     *
     * @throws Exception if JWT building or mocking fails
     */
    @Test
    void getAllIssuanceStatementsFor_whenIdTsValid_thenIdTsIncludedExactlyOnce() throws Exception {
        String idTsJwt = buildJwt(List.of(), Instant.now().plusSeconds(3600));
        when(trustProtocol20Api.getIdTS(eq(ISSUER_DID))).thenReturn(Mono.just(idTsJwt));
        when(trustProtocol20Api.getActivePiTLS()).thenReturn(Mono.just("piTLS-jwt"));
        when(trustProtocol20Api.getActiveNcTLS()).thenReturn(Mono.just("ncTLS-jwt"));
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of("piaTS-jwt")));

        List<String> statements = cacheService.getAllIssuanceStatementsFor(ISSUER_DID);

        assertThat(statements)
                .as("the single idTS must be included exactly once")
                .containsOnlyOnce(idTsJwt);
        assertThat(statements).contains("piTLS-jwt", "ncTLS-jwt", "piaTS-jwt");
        verify(trustProtocol20Api, times(1)).getIdTS(eq(ISSUER_DID));
    }

    /**
     * Verifies that an invalid {@code idTS} is not handed to the issuer trust evaluation.
     * Without a valid statement {@code viTM} cannot be set, because the statement is filtered
     * out here before the trust markers are computed.
     *
     * @throws Exception if JWT building or mocking fails
     */
    @Test
    void getAllIssuanceStatementsFor_whenIdTsInvalid_thenIdTsOmitted() throws Exception {
        String invalidIdTsJwt = buildJwt(List.of(), Instant.now().minusSeconds(60));
        when(trustProtocol20Api.getIdTS(eq(ISSUER_DID))).thenReturn(Mono.just(invalidIdTsJwt));
        when(statementValidator.trustStatementValidityWindow(eq(invalidIdTsJwt)))
                .thenReturn(new TrustStatementValidationResult(false, 0));
        when(trustProtocol20Api.getActivePiTLS()).thenReturn(Mono.just("piTLS-jwt"));
        when(trustProtocol20Api.getActiveNcTLS()).thenReturn(Mono.just("ncTLS-jwt"));
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of()));

        List<String> statements = cacheService.getAllIssuanceStatementsFor(ISSUER_DID);

        assertThat(statements)
                .as("an invalid idTS must not be returned, so viTM cannot be derived from it")
                .doesNotContain(invalidIdTsJwt);
        assertThat(statements).containsExactlyInAnyOrder("piTLS-jwt", "ncTLS-jwt");
    }

    @Test
    void getAllIssuanceStatementsFor_whenNcTlsValid_thenNcTlsIncludedExactlyOnce() throws Exception {
        String ncTlsJwt = buildJwt(List.of(), Instant.now().plusSeconds(3600));
        when(trustProtocol20Api.getIdTS(eq(ISSUER_DID))).thenReturn(Mono.just("idTS-jwt"));
        when(trustProtocol20Api.getActivePiTLS()).thenReturn(Mono.just("piTLS-jwt"));
        when(trustProtocol20Api.getActiveNcTLS()).thenReturn(Mono.just(ncTlsJwt));
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of()));

        List<String> statements = cacheService.getAllIssuanceStatementsFor(ISSUER_DID);

        assertThat(statements)
                .as("the single ncTLS must be included exactly once")
                .containsOnlyOnce(ncTlsJwt);
        assertThat(statements).contains("idTS-jwt", "piTLS-jwt");
        verify(trustProtocol20Api, times(1)).getActiveNcTLS();
    }

    @Test
    void getAllIssuanceStatementsFor_whenNcTlsInvalid_thenNcTlsOmitted() throws Exception {
        String invalidNcTlsJwt = buildJwt(List.of(), Instant.now().minusSeconds(60));
        when(trustProtocol20Api.getIdTS(eq(ISSUER_DID))).thenReturn(Mono.just("idTS-jwt"));
        when(statementValidator.trustStatementValidityWindow(eq(invalidNcTlsJwt)))
                .thenReturn(new TrustStatementValidationResult(false, 0));
        when(trustProtocol20Api.getActivePiTLS()).thenReturn(Mono.just("piTLS-jwt"));
        when(trustProtocol20Api.getActiveNcTLS()).thenReturn(Mono.just(invalidNcTlsJwt));
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of()));

        List<String> statements = cacheService.getAllIssuanceStatementsFor(ISSUER_DID);

        assertThat(statements)
                .as("an invalid ncTLS must not be returned, so caTM cannot be derived from it")
                .doesNotContain(invalidNcTlsJwt);
        assertThat(statements).containsExactlyInAnyOrder("idTS-jwt", "piTLS-jwt");
    }

    @Test
    void getAllIssuanceStatementsFor_whenPiTlsValid_thenPiTlsIncludedExactlyOnce() throws Exception {
        String piTlsJwt = buildJwt(List.of(), Instant.now().plusSeconds(3600));
        when(trustProtocol20Api.getIdTS(eq(ISSUER_DID))).thenReturn(Mono.just("idTS-jwt"));
        when(trustProtocol20Api.getActivePiTLS()).thenReturn(Mono.just(piTlsJwt));
        when(trustProtocol20Api.getActiveNcTLS()).thenReturn(Mono.just("ncTLS-jwt"));
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of()));

        List<String> statements = cacheService.getAllIssuanceStatementsFor(ISSUER_DID);

        assertThat(statements)
                .as("the single piTLS must be included exactly once")
                .containsOnlyOnce(piTlsJwt);
        assertThat(statements).contains("idTS-jwt", "ncTLS-jwt");
        verify(trustProtocol20Api, times(1)).getActivePiTLS();
    }

    @Test
    void getAllIssuanceStatementsFor_whenPiTlsInvalid_thenPiTlsOmitted() throws Exception {
        String invalidPiTlsJwt = buildJwt(List.of(), Instant.now().minusSeconds(60));
        when(trustProtocol20Api.getIdTS(eq(ISSUER_DID))).thenReturn(Mono.just("idTS-jwt"));
        when(statementValidator.trustStatementValidityWindow(eq(invalidPiTlsJwt)))
                .thenReturn(new TrustStatementValidationResult(false, 0));
        when(trustProtocol20Api.getActivePiTLS()).thenReturn(Mono.just(invalidPiTlsJwt));
        when(trustProtocol20Api.getActiveNcTLS()).thenReturn(Mono.just("ncTLS-jwt"));
        when(trustProtocol20Api.getNewestPiaTS(eq(ISSUER_DID), isNull()))
                .thenReturn(Mono.just(List.of()));

        List<String> statements = cacheService.getAllIssuanceStatementsFor(ISSUER_DID);

        assertThat(statements)
                .as("an invalid piTLS must not be returned, so gucTM cannot be evaluated from it")
                .doesNotContain(invalidPiTlsJwt);
        assertThat(statements).containsExactlyInAnyOrder("idTS-jwt", "ncTLS-jwt");
    }
    // --- helpers ---

    /**
     * Builds a minimal HMAC-signed JWT containing an {@code authorized_fields} claim and the
     * given {@code exp}. The signature is irrelevant for unit tests that do not perform
     * cryptographic verification.
     */
    private static String buildJwt(List<String> authorizedFields, Instant exp) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .claim("authorized_fields", authorizedFields)
                .expirationTime(Date.from(exp))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(HMAC_SECRET));
        return jwt.serialize();
    }

    private static String buildVqpsJwt(UUID jti, String subject, String scope, Instant exp) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .jwtID(jti.toString())
                .subject(subject)
                .claim("request", Map.of("type", "DCQL", "scope", scope, "query", Map.of()))
                .expirationTime(Date.from(exp))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(new JOSEObjectType("swiyu-verification-query-public-statement+jwt")).build(), claims);
        jwt.sign(new MACSigner(HMAC_SECRET));
        return jwt.serialize();
    }
}




