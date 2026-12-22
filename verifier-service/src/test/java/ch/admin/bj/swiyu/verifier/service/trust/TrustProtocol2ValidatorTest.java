package ch.admin.bj.swiyu.verifier.service.trust;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;

import ch.admin.bj.swiyu.verifier.common.config.TrustRegistryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.SignedJWT;

import ch.admin.bj.swiyu.verifier.service.publickey.DidResolverFacade;
import ch.admin.bj.swiyu.verifier.service.statuslist.StatusListResolver;

/**
 * Unit tests for {@link TrustProtocol2Validator}.
 * The real {@link ch.admin.bj.swiyu.tsverifier.TrustStatementVerifier} is used
 * to evaluate the statements; the {@link TrustStatementCacheService} is mocked
 * so no network calls are required.
 *
 * <p>The tests focus on the governed-use-case authorization trust marker
 * ({@code gucaTM}) for issuers when the Trust Registry returns <b>multiple</b>
 * {@code piaTS}. Per Trust Protocol 2.0, {@code gucaTM} must be set as soon as
 * <em>at least one</em> of the applicable (i.e. valid, non-filtered) statements
 * authorizes the issued VCT; a second statement for another VCT must neither
 * override nor suppress it.</p>
 */
class TrustProtocol2ValidatorTest {

    @Mock
    private TrustStatementCacheService statementProvider;
    @Mock
    private StatusListResolver statusListResolverAdapter;
    @Mock
    private DidResolverFacade keyLoader;

    @Mock
    private TrustRegistryProperties trustRegistryProperties;

    private TrustProtocol2Validator validator;
    private static final String TRUST_ROOT = "did:webvh:testscid:anchor1";
    private static final String TRUST_ROOT_KID = TRUST_ROOT + "#key-1";
    private static final String ISSUER_DID = "did:webvh:testscid:issuer";
    private static final String OTHER_ISSUER_DID = "did:webvh:testscid:otherIssuer";
    private static final String TRUSTED_VCT = "urn::trusted:test:vct";
    private static final String OTHER_VCT = "urn::other:test:vct";
    private static final String THIRD_VCT = "urn::third:test:vct";
    private TestTrustStatementGenerator trustStatementGenerator;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        validator = new TrustProtocol2Validator(statementProvider, trustRegistryProperties);
        when(trustRegistryProperties.getTrustIssuerDid()).thenReturn(TRUST_ROOT);
        ECKey mockKey = new ECKeyGenerator(Curve.P_256).keyID(TRUST_ROOT_KID).generate();
        trustStatementGenerator = new TestTrustStatementGenerator(mockKey);

        when(keyLoader.resolveKey(anyString())).thenReturn(mockKey.toPublicJWK());
        when(statusListResolverAdapter.resolveStatusList(anyString())).then(a -> trustStatementGenerator.generateTokenStatusList(TRUST_ROOT_KID, a.getArgument(0)));
    }

    @Test
    void isTrusted_whenExactlyOneValidIdTs_thenViTmIsSet() {
        // given: one idTS for the issuer available
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiaTs(List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.identityTrustMarker())
                .as("viTM must be set for the single valid idTS of the issuer")
                .isTrue();
        assertThat(marker.isTrusted()).isTrue();
    }

    @Test
    void isTrusted_whenIdTsInvalid_thenViTmIsNotSet() {
        // given: 1 invalid idTS -> verifier receives no idTS
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithIdTs(null, List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.identityTrustMarker())
                .as("viTM requires a valid idTS and must not be set otherwise")
                .isFalse();
        assertThat(marker.isTrusted()).isFalse();
    }

    @Test
    void isTrusted_whenIdTsBelongsToAnotherActor_thenViTmIsNotSet() {
        // given: idTS is available but issued for a different actor
        var foreignIdTs = trustStatementGenerator.generateIdTsJwt(TRUST_ROOT_KID, OTHER_ISSUER_DID);
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithIdTs(foreignIdTs, List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.identityTrustMarker())
                .as("an idTS for another actor must not set viTM for this issuer")
                .isFalse();
        assertThat(marker.isTrusted()).isFalse();
    }

    @Test
    void isTrusted_whenExactlyOneValidNcTlsAndActorNotListed_thenCaTmIsSet() {
        // given: exactly one valid ncTLS (stored 1:1) that does not list the actor
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiaTs(List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.compliantActorTrustMarker())
                .as("caTM must be set when a valid ncTLS does not list the actor")
                .isTrue();
        assertThat(marker.isTrusted()).isTrue();
    }

    @Test
    void isTrusted_whenActorListedInNcTls_thenCaTmIsNotSet() {
        // given: the single valid ncTLS lists the actor as non-compliant
        var ncTlsListingIssuer = trustStatementGenerator.generateNcTlsJwt(TRUST_ROOT_KID, ISSUER_DID);
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithNcTls(ncTlsListingIssuer, List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.compliantActorTrustMarker())
                .as("caTM must not be set when the valid ncTLS lists the actor as non-compliant")
                .isFalse();
        assertThat(marker.isTrusted()).isFalse();
    }

    @Test
    void isTrusted_whenNcTlsInvalid_thenCaTmIsNotSet() {
        // given: an invalid ncTLS is filtered out by the cache service -> verifier receives none
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithNcTls(null, List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.compliantActorTrustMarker())
                .as("caTM requires a valid ncTLS and must not be set otherwise")
                .isFalse();
        assertThat(marker.isTrusted()).isFalse();
    }

    @Test
    void isTrusted_whenMultiplePiaTsAndOneAuthorizesIssuedVct_thenGucaTmIsSet() {
        // given: three piaTS, only the 2nd authorizes the issued VCT
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiaTs(List.of(
                        piaTsFor(ISSUER_DID, OTHER_VCT),
                        piaTsFor(ISSUER_DID, TRUSTED_VCT),
                        piaTsFor(ISSUER_DID, THIRD_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert: the matching statement must not be shadowed by the others
        assertThat(marker.governedUseCaseTrustMarker()).isTrue();
        assertThat(marker.governedUseCaseAuthorizationTrustMarker())
                .as("gucaTM must be set when at least one piaTS authorizes the issued VCT")
                .isTrue();
        assertThat(marker.isTrusted()).isTrue();
    }

    @Test
    void isTrusted_whenMultiplePiaTsButNoneAuthorizesIssuedVct_thenGucaTmIsNotSet() {
        // given: piaTS exist, but only for other VCTs
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiaTs(List.of(
                        piaTsFor(ISSUER_DID, OTHER_VCT),
                        piaTsFor(ISSUER_DID, THIRD_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.governedUseCaseTrustMarker()).isTrue();
        assertThat(marker.governedUseCaseAuthorizationTrustMarker())
                .as("gucaTM must stay unset when no piaTS authorizes the issued VCT")
                .isFalse();
        assertThat(marker.isTrusted()).isFalse();
    }

    @Test
    void isTrusted_whenNoValidPiaTsAvailable_thenGucaTmIsNotSet() {
        // given: all piaTS are invalid -> verifier only receives the remaining issuance statements
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiaTs(List.of()));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.governedUseCaseAuthorizationTrustMarker())
                .as("gucaTM requires at least one valid piaTS, even if the VCT is governed")
                .isFalse();
        assertThat(marker.isTrusted()).isFalse();
    }

    @Test
    void isTrusted_whenPiaTsForIssuedVctBelongsToAnotherActor_thenGucaTmIsNotSet() {
        // given: a piaTS for the issued VCT exists, but it was issued for a different actor
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiaTs(List.of(
                        piaTsFor(OTHER_ISSUER_DID, TRUSTED_VCT),
                        piaTsFor(ISSUER_DID, OTHER_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.governedUseCaseAuthorizationTrustMarker())
                .as("a piaTS issued to another actor must not authorize this issuer")
                .isFalse();
        assertThat(marker.isTrusted()).isFalse();
    }

    @Test
    void isTrusted_whenExactlyOneValidPiTlsContainsVct_thenGucTmIsSet() {
        // given: exactly one valid piTLS (stored 1:1) that lists the issued VCT as protected
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiaTs(List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.governedUseCaseTrustMarker())
                .as("gucTM must be set when the single valid piTLS protects the issued VCT")
                .isTrue();
        assertThat(marker.isTrusted()).isTrue();
    }

    @Test
    void isTrusted_whenValidPiTlsDoesNotContainVct_thenGucTmIsNotSet() {
        // given: the single valid piTLS protects other VCTs only
        var otherVctPiTls = trustStatementGenerator.generatePiTlsJwt(TRUST_ROOT_KID, OTHER_VCT);
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiTls(otherVctPiTls, List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.governedUseCaseTrustMarker())
                .as("gucTM must not be set when the valid piTLS does not protect the issued VCT")
                .isFalse();
        assertThat(marker.isTrusted())
                .as("a non-governed VCT does not require gucaTM, so the issuer stays trusted")
                .isTrue();
    }

    @Test
    void isTrusted_whenPiTlsInvalid_thenGucTmDefaultsToGoverned() {
        // given: an invalid piTLS is filtered out by the cache service -> no protection info available
        when(statementProvider.getAllIssuanceStatementsFor(anyString()))
                .thenReturn(statementsWithPiTls(null, List.of(piaTsFor(ISSUER_DID, TRUSTED_VCT))));

        // act
        var marker = validator.isTrusted(ISSUER_DID, TRUSTED_VCT);

        // assert
        assertThat(marker.governedUseCaseTrustMarker())
                .as("without a valid piTLS the VCT is assumed to be governed (current default)")
                .isTrue();
        assertThat(marker.isTrusted()).isTrue();
    }

    /**
     * Builds the statement set as returned by {@link TrustStatementCacheService} for an
     * issuer: {@code idTS}, {@code ncTLS}, {@code piTLS} plus the supplied {@code piaTS}.
     *
     * <p>The cache service only returns statements that passed validation, so the
     * {@code piaTS} passed here represent the <em>valid</em> statements.</p>
     *
     * @param piaTs the valid piaTS statements available for the issuer
     * @return the serialized statement list handed to the trust statement verifier
     */
    private List<String> statementsWithPiaTs(List<SignedJWT> piaTs) {
        return statementsWithIdTs(idTs(), piaTs);
    }

    /**
     * Builds the statement set for an issuer with an explicit {@code idTS}.
     *
     * @param idTs  the idTS to include, or {@code null} to omit it (as the cache service does
     *              for an invalid statement)
     * @param piaTs the valid piaTS statements available for the issuer
     * @return the serialized statement list handed to the trust statement verifier
     */
    private List<String> statementsWithIdTs(SignedJWT idTs, List<SignedJWT> piaTs) {
        return buildStatements(idTs, compliantActorNcTls(), protectedVctPiTls(), piaTs);
    }

    private List<String> statementsWithNcTls(SignedJWT ncTls, List<SignedJWT> piaTs) {
        return buildStatements(idTs(), ncTls, protectedVctPiTls(), piaTs);
    }

    private List<String> statementsWithPiTls(SignedJWT piTls, List<SignedJWT> piaTs) {
        return buildStatements(idTs(), compliantActorNcTls(), piTls, piaTs);
    }

    private List<String> buildStatements(SignedJWT idTs, SignedJWT ncTls, SignedJWT piTls, List<SignedJWT> piaTs) {
        List<SignedJWT> statements = new ArrayList<>();
        if (idTs != null) {
            statements.add(idTs);
        }
        if (ncTls != null) {
            statements.add(ncTls);
        }
        if (piTls != null) {
            statements.add(piTls);
        }
        statements.addAll(piaTs);
        return statements.stream().map(SignedJWT::serialize).toList();
    }

    private SignedJWT idTs() {
        return trustStatementGenerator.generateIdTsJwt(TRUST_ROOT_KID, ISSUER_DID);
    }

    private SignedJWT compliantActorNcTls() {
        return trustStatementGenerator.generateNcTlsJwt(TRUST_ROOT_KID, "someOtherDid");
    }

    private SignedJWT protectedVctPiTls() {
        return trustStatementGenerator.generatePiTlsJwt(TRUST_ROOT_KID, TRUSTED_VCT);
    }

    private SignedJWT piaTsFor(String subject, String vct) {
        return trustStatementGenerator.generatePiaTsJwt(TRUST_ROOT_KID, subject, vct);
    }
}

