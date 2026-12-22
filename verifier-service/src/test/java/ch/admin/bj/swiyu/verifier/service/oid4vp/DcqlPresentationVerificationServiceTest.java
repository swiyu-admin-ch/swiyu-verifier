package ch.admin.bj.swiyu.verifier.service.oid4vp;

import ch.admin.bj.swiyu.sdjwtverifier.SdJwt;
import ch.admin.bj.swiyu.statuslist.dto.StatusVerificationResultDto;
import ch.admin.bj.swiyu.verifier.common.DcqlTestHelper;
import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationError;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationException;
import ch.admin.bj.swiyu.verifier.domain.SdJwtVerificationResult;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlClaim;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlCredential;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlCredentialMeta;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlQuery;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationDCQLRequestDto;
import ch.admin.bj.swiyu.verifier.service.management.DcqlMapper;
import ch.admin.bj.swiyu.verifier.service.sdjwt.SdJwtVpTokenVerifier;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jwt.JWTClaimsSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.stream.Stream;

import static ch.admin.bj.swiyu.verifier.common.DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DcqlPresentationVerificationServiceTest {

    private static final String CREDENTIAL_ID = "cred-1";
    private static final String VCT = "vct:test";

    private SdJwtVpTokenVerifier sdJwtLegacyPresentationVerifier;
    private DcqlPresentationVerificationService dcqlPresentationVerificationService;
    private ApplicationProperties applicationProperties;

    @BeforeEach
    void setUp() {
        sdJwtLegacyPresentationVerifier = mock(SdJwtVpTokenVerifier.class);
        ObjectMapper objectMapper = new ObjectMapper();
        applicationProperties = mock(ApplicationProperties.class);

        when(applicationProperties.getMaxVcsAccepted()).thenReturn(2);
        dcqlPresentationVerificationService = new DcqlPresentationVerificationService(sdJwtLegacyPresentationVerifier, objectMapper, applicationProperties);
    }

    @Test
    void process_happyPath_returnsJsonWithClaims() {
        // Arrange
        var management = mock(Management.class);
        var DCQL_QUERY_ID = "cred-1";
        var REQUESTED_CLAIM = "given_name";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var claims = List.of(new DcqlClaim(REQUESTED_CLAIM, List.of(REQUESTED_CLAIM), null));
        var requestedCredential = DcqlCredential.builder()
            .id(DCQL_QUERY_ID)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(meta)
            .claims(claims)
            .requireCryptographicHolderBinding(true)
            .multiple(false)
            .build();
        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);

        var vpToken = "vp-token-sdjwt";
        var request = new VerificationPresentationDCQLRequestDto(Map.of(DCQL_QUERY_ID, List.of(vpToken)));

        var sdJwt = mock(SdJwt.class);
        when(sdJwtLegacyPresentationVerifier.verifySdJwtVpToken(vpToken, management, requestedCredential.isCryptographicHolderBindingRequired()) ).thenReturn(
            SdJwtVerificationResult.builder().sdJwt(sdJwt).statusVerificationResult(Optional.of(new StatusVerificationResultDto(true, Optional.of(0)))).build());

        Map<String, Object> claimMap = Map.of(REQUESTED_CLAIM, "Alice", "vct", "vct:test");
        // simulate extraction of claims from SdJwt via mocked JWTClaimsSet
        JWTClaimsSet claimsObj = mock(JWTClaimsSet.class);
        when(claimsObj.getClaims()).thenReturn(claimMap);
        when(sdJwt.getClaims()).thenReturn(claimsObj);
        when(sdJwt.getResolvedClaims()).thenReturn(claimMap);

        // Act
        var result = dcqlPresentationVerificationService.processVerificationPresentation(management, request);
        var resultJson = result.verifiedResponsesJsonString();
        var dcqlResult = result.dcqlResponse();
        // Assert

        assertThat(dcqlResult)
                .hasSize(1)
                .containsKey(DCQL_QUERY_ID);
        var dcqlCredentialResult = dcqlResult.get(DCQL_QUERY_ID);
        assertThat(dcqlCredentialResult).as("Only name was requested")
                .hasSize(1)
                .containsKey(REQUESTED_CLAIM)
                .containsValue(List.of("Alice"));

        // Deprecated
        assertThat(resultJson)
                .as("Id of dcql query should be present").contains("\"" + DCQL_QUERY_ID + "\"")
                .as("Value should be present with path name").contains("\"given_name\":\"Alice\"");
    }

    @Test
    void process_missingVpToken_throwsVerificationException() {
        // Arrange
        var management = mock(Management.class);
        var credentialId = "cred-1";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var requestedCredential = DcqlCredential.builder()
            .id(credentialId)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(meta)
            .claims(List.of())
            .requireCryptographicHolderBinding(true)
            .multiple(false)
            .build();
        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);

        var request = new VerificationPresentationDCQLRequestDto(Map.of()); // missing token for cred-1

        // Act + Assert
        var ex = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals(VerificationError.INVALID_REQUEST, ex.getErrorType());
    }

    @ParameterizedTest
    @MethodSource("faultyVpTokenSource")
    void process_faultyVpToken_throwsVerificationException(List<String> vpTokens) {
        // Arrange
        var management = mock(Management.class);
        var credentialId = "cred-1";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var requestedCredential = DcqlCredential.builder()
                .id(credentialId)
                .format(DC_SD_JWT_CREDENTIAL_FORMAT)
                .meta(meta)
                .claims(List.of())
                .requireCryptographicHolderBinding(true)
                .multiple(false)
                .build();
        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);

        var presentation = new HashMap<String, List<String>>();
        presentation.put(credentialId, vpTokens);
        var request = new VerificationPresentationDCQLRequestDto(presentation);

        // Act + Assert
        var ex = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals(VerificationError.INVALID_REQUEST, ex.getErrorType());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = {false})
    void process_whenNotMultiple_throwsVerificationException(Boolean multiple) {
        // Arrange
        var management = mock(Management.class);
        var credentialId = "cred-1";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var claims = List.of(new DcqlClaim(null, List.of("given_name"), null));
                var requestedCredential = DcqlCredential.builder()
            .id(credentialId)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(meta)
            .claims(claims)
            .requireCryptographicHolderBinding(true)
            .multiple(multiple)
            .build();
        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);
        var vpToken = "vp-token-sdjwt";
        // Create Presentation with 2 credentials being presented
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialId, List.of(vpToken, vpToken)));
        var exp = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals("Expected only 1 vp token for cred-1", exp.getErrorDescription());
    }

    @Test
    void process_whenTooManyInMultiple_throwsVerificationException() {
        // Arrange
        var management = mock(Management.class);
        var credentialId = "cred-1";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var claims = List.of(new DcqlClaim(null, List.of("given_name"), null));
        var requestedCredential = DcqlCredential.builder()
            .id(credentialId)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(meta)
            .claims(claims)
            .requireCryptographicHolderBinding(true)
            .multiple(true)
            .build();
        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);
        var vpToken = "vp-token-sdjwt";
        // Create Presentation with 2 credentials being presented
        List<String> vpTokens = new ArrayList<>();
        for (int i = 0; i < applicationProperties.getMaxVcsAccepted() + 1; i++) {
            vpTokens.add(vpToken);
        }
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialId, vpTokens));
        var exp = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals("Cannot Accept more than 2 vcs received 3", exp.getErrorDescription());
    }

    @Test
    void process_managementHasNoDcqlQuery_throwsVerificationException() {
        // Arrange: legacy verification request without a DCQL query, but wallet responds in DCQL format
        var management = mock(Management.class);
        when(management.getDcqlQuery()).thenReturn(null);
        var request = new VerificationPresentationDCQLRequestDto(Map.of());

        // Act + Assert
        var ex = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals(VerificationError.INVALID_REQUEST, ex.getErrorType());
        assertEquals("No DCQL query configured for this verification request", ex.getErrorDescription());
    }

    @Test
    void process_vpTokenMapValueIsNull_throwsVerificationException() {
        // Arrange: vp_token={"cred-1":null} -> map contains the key but with a null value
        var management = mock(Management.class);
        var credentialId = "cred-1";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var claims = List.of(new DcqlClaim(null, List.of("given_name"), null));
        var requestedCredential = DcqlCredential.builder()
            .id(credentialId)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(meta)
            .claims(claims)
            .requireCryptographicHolderBinding(true)
            .multiple(false)
            .build();
        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);

        var vpTokenMap = new java.util.HashMap<String, List<String>>();
        vpTokenMap.put(credentialId, null);
        var request = new VerificationPresentationDCQLRequestDto(vpTokenMap);

        // Act + Assert
        var ex = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals(VerificationError.INVALID_REQUEST, ex.getErrorType());
        assertEquals("Vp token entry for requested credential id " + credentialId + " must not be null", ex.getErrorDescription());
    }

    @Test
    void process_vpTokenListContainsNullEntry_throwsVerificationException() {
        // Arrange: vp_token={"cred-1":[null]} -> list contains a null element
        var management = mock(Management.class);
        var credentialId = "cred-1";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var claims = List.of(new DcqlClaim(null, List.of("given_name"), null));
        var requestedCredential = DcqlCredential.builder()
            .id(credentialId)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(meta)
            .claims(claims)
            .requireCryptographicHolderBinding(true)
            .multiple(false)
            .build();
        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);

        var vpTokens = new ArrayList<String>();
        vpTokens.add(null);
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialId, vpTokens));

        // Act + Assert
        var ex = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals(VerificationError.INVALID_REQUEST, ex.getErrorType());
        assertEquals("Vp token list for requested credential id " + credentialId + " must not contain null entries", ex.getErrorDescription());
    }

    @Test
    void process_noMatchingVctAfterFilter_throwsVerificationExceptionNotNoSuchElement() {
        // Regression test for a previously reported NoSuchElementException (Example 4):
        // when no presented credential matches the requested vct_values, filterByVct returns an empty
        // list. Calling getFirst() on it must not raise NoSuchElementException but a clean VerificationException.
        var management = mock(Management.class);
        var credentialId = "cred-1";
        var meta = new DcqlCredentialMeta(null, List.of("vct:test"), null);
        var claims = List.of(new DcqlClaim(null, List.of("given_name"), null));
        var requestedCredential = DcqlCredential.builder()
            .id(credentialId)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(meta)
            .claims(claims)
            .requireCryptographicHolderBinding(true)
            .multiple(false)
            .build();

        var dcqlQuery = new DcqlQuery(List.of(requestedCredential), null);
        when(management.getDcqlQuery()).thenReturn(dcqlQuery);

        var vpToken = "vp-token-sdjwt";
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialId, List.of(vpToken)));

        Map<String, Object> claimsMap = mock(Map.class);
        var sdJwt = mock(SdJwt.class);
        var claimsSet = mock(JWTClaimsSet.class);
        when(sdJwt.getClaims()).thenReturn(claimsSet);
        when(claimsSet.getClaims()).thenReturn(claimsMap);
        when(claimsMap.get("vct")).thenReturn(List.of());

        when(sdJwtLegacyPresentationVerifier.verifySdJwtVpToken(vpToken, management, requestedCredential.isCryptographicHolderBindingRequired()))
            .thenReturn(SdJwtVerificationResult.builder().sdJwt(sdJwt).statusVerificationResult(Optional.empty()).build());
        // No presented SD-JWT matches the requested vct -> empty list

        // Act + Assert
        var ex = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals(VerificationError.INVALID_REQUEST, ex.getErrorType());
        assertEquals("No matching SD-JWT for requested credential id " + credentialId, ex.getErrorDescription());
    }

    @Test
    void process_trustedAuthoritiesFromDto_whenIssuerDidMatches_returnsRequestedClaims() {
        // Arrange: trusted_authorities is declared on the DcqlCredentialDto and must be mapped to the
        // domain credential and applied when verifying the presentation.
        var requestedCredential = credentialFromDto("""
                [{"type": "did", "values": ["did:webvh:scid:trusted-issuer"]}]""");
        assertThat(requestedCredential.getTrustedAuthorities())
                .as("trusted_authorities of the DTO should be mapped to the domain model")
                .singleElement()
                .satisfies(authority -> assertThat(authority.getValues()).containsExactly("did:webvh:scid:trusted-issuer"));

        var management = managementWith(requestedCredential);
        var sdJwt = mockSdJwt("did:webvh:scid:trusted-issuer#key-1", "Alice");
        when(sdJwtLegacyPresentationVerifier.verifySdJwtVpToken(anyString(), eq(management), anyBoolean()))
                .thenReturn(sdJwtVerificationResult(sdJwt));
        var request = new VerificationPresentationDCQLRequestDto(Map.of(CREDENTIAL_ID, List.of("vp-token-sdjwt")));

        // Act
        var result = dcqlPresentationVerificationService.processVerificationPresentation(management, request);

        // Assert
        assertThat(result.dcqlResponse().get(CREDENTIAL_ID))
                .containsEntry("given_name", List.of("Alice"));
    }

    @Test
    void process_trustedAuthoritiesFromDto_whenIssuerDidDoesNotMatch_throwsVerificationException() {
        // Arrange: the presented credential is valid, but its issuer is not part of trusted_authorities
        var requestedCredential = credentialFromDto("""
                [{"type": "did", "values": ["did:webvh:scid:other-issuer"]}]""");
        var management = managementWith(requestedCredential);
        var sdJwt = mockSdJwt("did:webvh:scid:trusted-issuer#key-1", "Alice");
        when(sdJwtLegacyPresentationVerifier.verifySdJwtVpToken(anyString(), eq(management), anyBoolean()))
                .thenReturn(sdJwtVerificationResult(sdJwt));
        var request = new VerificationPresentationDCQLRequestDto(Map.of(CREDENTIAL_ID, List.of("vp-token-sdjwt")));

        // Act + Assert
        var ex = assertThrows(VerificationException.class, () -> dcqlPresentationVerificationService.processVerificationPresentation(management, request));
        assertEquals(VerificationError.INVALID_REQUEST, ex.getErrorType());
        assertEquals("No matching SD-JWT for requested credential id " + CREDENTIAL_ID, ex.getErrorDescription());
    }

    @Test
    void process_trustedAuthoritiesFromDto_whenNotConfigured_doesNotFilterByIssuer() {
        // Arrange: without trusted_authorities any issuer DID is accepted
        var requestedCredential = credentialFromDto(null);
        assertThat(requestedCredential.getTrustedAuthorities()).isNull();

        var management = managementWith(requestedCredential);
        var sdJwt = mockSdJwt("did:webvh:scid:any-issuer#key-1", "Alice");
        when(sdJwtLegacyPresentationVerifier.verifySdJwtVpToken(anyString(), eq(management), anyBoolean()))
                .thenReturn(sdJwtVerificationResult(sdJwt));
        var request = new VerificationPresentationDCQLRequestDto(Map.of(CREDENTIAL_ID, List.of("vp-token-sdjwt")));

        // Act
        var result = dcqlPresentationVerificationService.processVerificationPresentation(management, request);

        // Assert
        assertThat(result.dcqlResponse().get(CREDENTIAL_ID))
                .containsEntry("given_name", List.of("Alice"));
    }

    @Test
    void process_trustedAuthoritiesFromDto_whenOneOfMultipleAuthoritiesMatches_returnsRequestedClaims() {
        // Arrange: several Trusted Authorities Query entries, only the second one contains the issuer DID
        var requestedCredential = credentialFromDto("""
                [
                  {"type": "did", "values": ["did:webvh:scid:other-issuer"]},
                  {"type": "did", "values": ["did:webvh:scid:www.admin.ch"]}
                ]""");
        var management = managementWith(requestedCredential);
        var sdJwt = mockSdJwt("did:webvh:scid:www.admin.ch#assert-key-01", "Alice");
        when(sdJwtLegacyPresentationVerifier.verifySdJwtVpToken(anyString(), eq(management), anyBoolean()))
                .thenReturn(sdJwtVerificationResult(sdJwt));
        var request = new VerificationPresentationDCQLRequestDto(Map.of(CREDENTIAL_ID, List.of("vp-token-sdjwt")));

        // Act
        var result = dcqlPresentationVerificationService.processVerificationPresentation(management, request);

        // Assert
        assertThat(result.dcqlResponse().get(CREDENTIAL_ID))
                .containsEntry("given_name", List.of("Alice"));
    }

    @Test
    void process_trustedAuthoritiesFromDto_whenAuthorityTypeIsNotDid_isIgnored() {
        // Arrange: only entries of type "did" are evaluated, the other type must not reject the presentation
        var requestedCredential = credentialFromDto("""
                [
                  {"type": "trust-framework", "values": ["did:webvh:scid:trusted-issuer"]},
                  {"type": "did", "values": ["did:webvh:scid:trusted-issuer"]}
                ]""");
        var management = managementWith(requestedCredential);
        var sdJwt = mockSdJwt("did:webvh:scid:trusted-issuer#key-1", "Alice");
        when(sdJwtLegacyPresentationVerifier.verifySdJwtVpToken(anyString(), eq(management), anyBoolean()))
                .thenReturn(sdJwtVerificationResult(sdJwt));
        var request = new VerificationPresentationDCQLRequestDto(Map.of(CREDENTIAL_ID, List.of("vp-token-sdjwt")));

        // Act
        var result = dcqlPresentationVerificationService.processVerificationPresentation(management, request);

        // Assert
        assertThat(result.dcqlResponse().get(CREDENTIAL_ID))
                .containsEntry("given_name", List.of("Alice"));
    }

    /**
     * Builds a credential query carrying {@code trusted_authorities} from a
     * {@link ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlCredentialDto} JSON, so that the DTO mapping is
     * covered as well as the verification logic.
     *
     * @param trustedAuthoritiesJson the JSON array for {@code trusted_authorities}, or {@code null} to omit it
     * @return the mapped domain credential
     */
    private static DcqlCredential credentialFromDto(String trustedAuthoritiesJson) {
        var trustedAuthoritiesProperty = trustedAuthoritiesJson == null
                ? ""
                : ",\n        \"trusted_authorities\": " + trustedAuthoritiesJson;
        var json = """
                {
                  "credentials": [{
                    "id": "%s",
                    "format": "%s",
                    "meta": { "vct_values": ["%s"] },
                    "claims": [{ "path": ["given_name"] }],
                    "require_cryptographic_holder_binding": true%s
                  }]
                }
                """.formatted(CREDENTIAL_ID, DC_SD_JWT_CREDENTIAL_FORMAT, VCT, trustedAuthoritiesProperty);
        return DcqlMapper.toDcqlQuery(DcqlTestHelper.stringToDcqlQueryDto(json)).getCredentials().getFirst();
    }

    private static Management managementWith(DcqlCredential requestedCredential) {
        var management = mock(Management.class);
        when(management.getDcqlQuery()).thenReturn(new DcqlQuery(List.of(requestedCredential), null));
        return management;
    }

    private static SdJwt mockSdJwt(String issuerKid, String givenName) {
        Map<String, Object> claimsMap = Map.of("vct", VCT, "given_name", givenName);
        var sdJwt = mock(SdJwt.class);
        var claims = mock(JWTClaimsSet.class);
        when(claims.getClaims()).thenReturn(claimsMap);
        when(sdJwt.getClaims()).thenReturn(claims);
        when(sdJwt.getResolvedClaims()).thenReturn(claimsMap);
        var header = mock(JWSHeader.class);
        when(header.getKeyID()).thenReturn(issuerKid);
        when(sdJwt.getHeader()).thenReturn(header);
        return sdJwt;
    }

    private static SdJwtVerificationResult sdJwtVerificationResult(SdJwt sdJwt) {
        return SdJwtVerificationResult.builder()
                .sdJwt(sdJwt)
                .statusVerificationResult(Optional.of(new StatusVerificationResultDto(true, Optional.of(0))))
                .build();
    }

    private static Stream<List<String>> faultyVpTokenSource() {
        var nullContainingList = new LinkedList<String>();
        nullContainingList.add(null);
        return Stream.of(null, List.of(), nullContainingList);
    }
}
