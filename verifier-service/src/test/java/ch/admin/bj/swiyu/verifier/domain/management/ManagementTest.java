package ch.admin.bj.swiyu.verifier.domain.management;

import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import ch.admin.bj.swiyu.verifier.domain.VerificationResultData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ManagementTest {

    private static final Duration CLAIM_TIMEOUT = Duration.ofMinutes(2);

    /**
     * Test case where a request nonce is generated for a management entity.
     * Expected result: the nonce is a canonical UUID version 4 using the IETF variant.
     */
    @Test
    public void testRequestNonce_isUuidVersion4() {
        Management management = Management.builder().build();

        UUID requestNonce = UUID.fromString(management.getRequestNonce());

        assertThat(requestNonce.toString()).isEqualTo(management.getRequestNonce());
        assertThat(requestNonce.version()).isEqualTo(4);
        assertThat(requestNonce.variant()).isEqualTo(2);
    }

    /**
     * Test case where two management entities are created.
     * Expected result: each entity receives a different request nonce.
     */
    @Test
    public void testRequestNonce_isFreshForEveryManagement() {
        Management firstManagement = Management.builder().build();
        Management secondManagement = Management.builder().build();

        assertThat(firstManagement.getRequestNonce()).isNotEqualTo(secondManagement.getRequestNonce());
    }

    /**
     * Test case where both expected and provided OAuth states are blank.
     * Expected result: true
     */
    @Test
    public void testMatchesOauthState_bothBlank() {
        Management management = Management.builder().oauthState("").build();
        String state = "";
        boolean result = management.matchesOauthState(state);
        assertThat(result).as("Both states should be considered matching when blank").isTrue();
    }

    /**
     * Test case where expected OAuth state is blank but provided state is not.
     * Expected result: false
     * This would inidcate that we received a response intended for another verifier!
     */
    @Test
    public void testMatchesOauthState_expectedBlank_providedNotBlank() {
        Management management = Management.builder().oauthState("").build();
        String state = "someState";
        boolean result = management.matchesOauthState(state);
        assertThat(result).as("Expected state is blank but provided state is not").isFalse();
    }

    /**
     * Test case where both expected and provided OAuth states are set and match.
     * Expected result: true
     */
    @Test
    public void testMatchesOauthState_bothNotBlank_andMatch() {
        Management management = Management.builder().oauthState("expectedState").build();
        String state = management.getOauthState();
        boolean result = management.matchesOauthState(state);
        assertThat(result).as("Both states should be considered matching when equal").isTrue();
    }

    /**
     * Test case where both expected and provided OAuth states are set and do not match.
     * Expected result: false
     */
    @Test
    public void testMatchesOauthState_bothNotBlank_andNotMatch() {
        Management management = Management.builder().oauthState("expectedState").build();
        String state = "differentState";
        boolean result = management.matchesOauthState(state);
        assertThat(result).as("Expected state and provided state should not match").isFalse();
    }

    /**
     * Test case where redirect URI already contains percent-encoded query parameter content.
     * Expected result: existing query parameter encoding is preserved and only response_code is appended.
     */
    @Test
    public void testVerificationDone_withPreEncodedRedirectUri_preservesEncoding() {
        Management management = Management.builder()
                .state(VerificationStatus.IN_PROGRESS)
                .redirectURI(URI.create("https://wallet.example/callback?session_nonce=sessionNonce%23details"))
                .build();

        management.verificationDone(VerificationResultData.builder()
                .verifiedResponsesJsonString("{}")
                .evaluations(Map.of())
                .vpTokens(Map.of())
                .build());

        String uri = management.getRedirectURI().toASCIIString();
        assertThat(uri).contains("session_nonce=sessionNonce%23details");
        assertThat(uri).doesNotContain("%2523");
        assertThat(uri).contains("response_code=");
    }

    /**
     * Test case where a pending session is claimed for processing.
     * Expected result: the session is IN_PROGRESS and the claim time is recorded.
     */
    @Test
    void claimForProcessing_pendingSession_recordsClaimTime() {
        Management management = openSession(VerificationStatus.PENDING, null);
        Instant before = Instant.now();

        management.claimForProcessing();

        assertThat(management.getState()).isEqualTo(VerificationStatus.IN_PROGRESS);
        assertThat(management.getClaimedAt()).isBetween(before, Instant.now());
    }

    /**
     * Test case where a session is claimed for longer than the claim timeout.
     * Expected result: the claim is stale.
     */
    @Test
    void hasStaleClaim_claimOlderThanTimeout_returnsTrue() {
        Management management = openSession(VerificationStatus.IN_PROGRESS, Instant.now().minus(Duration.ofMinutes(3)));

        assertThat(management.hasStaleClaim(CLAIM_TIMEOUT)).isTrue();
    }

    /**
     * Test case where a session has been claimed within the claim timeout.
     * Expected result: the claim is not stale.
     */
    @Test
    void hasStaleClaim_claimWithinTimeout_returnsFalse() {
        Management management = openSession(VerificationStatus.IN_PROGRESS, Instant.now().minus(Duration.ofMinutes(1)));

        assertThat(management.hasStaleClaim(CLAIM_TIMEOUT)).isFalse();
    }

    /**
     * Test case where a session was claimed by a version that did not record the claim time.
     * Expected result: the claim is not stale, as its age is unknown.
     */
    @Test
    void hasStaleClaim_withoutClaimTime_returnsFalse() {
        Management management = openSession(VerificationStatus.IN_PROGRESS, null);

        assertThat(management.hasStaleClaim(CLAIM_TIMEOUT)).isFalse();
    }

    /**
     * Test case where a session is not in progress but carries an old claim time.
     * Expected result: the claim is not stale, as the session is not claimed.
     */
    @ParameterizedTest
    @EnumSource(value = VerificationStatus.class, names = {"PENDING", "SUCCESS", "FAILED"})
    void hasStaleClaim_sessionNotInProgress_returnsFalse(VerificationStatus state) {
        Management management = openSession(state, Instant.now().minus(Duration.ofMinutes(3)));

        assertThat(management.hasStaleClaim(CLAIM_TIMEOUT)).isFalse();
    }

    /**
     * Test case where the stale claim of a session is taken over.
     * Expected result: the session stays IN_PROGRESS and the claim time is renewed.
     */
    @Test
    void takeOverStaleClaim_staleClaim_renewsClaimTime() {
        Management management = openSession(VerificationStatus.IN_PROGRESS, Instant.now().minus(Duration.ofMinutes(3)));
        Instant before = Instant.now();

        management.takeOverStaleClaim(CLAIM_TIMEOUT);

        assertThat(management.getState()).isEqualTo(VerificationStatus.IN_PROGRESS);
        assertThat(management.getClaimedAt()).isBetween(before, Instant.now());
        assertThat(management.hasStaleClaim(CLAIM_TIMEOUT)).isFalse();
    }

    /**
     * Test case where a claim made within the claim timeout should be taken over.
     * Expected result: the takeover is rejected and the claim is left unchanged.
     */
    @Test
    void takeOverStaleClaim_claimWithinTimeout_throwsProcessClosedException() {
        Instant claimedAt = Instant.now().minus(Duration.ofMinutes(1));
        Management management = openSession(VerificationStatus.IN_PROGRESS, claimedAt);

        assertThatThrownBy(() -> management.takeOverStaleClaim(CLAIM_TIMEOUT)).isInstanceOf(ProcessClosedException.class);
        assertThat(management.getClaimedAt()).isEqualTo(claimedAt);
    }

    /**
     * Test case where the stale claim of an expired session should be taken over.
     * Expected result: the takeover is rejected, as an expired session is closed.
     */
    @Test
    void takeOverStaleClaim_expiredSession_throwsProcessClosedException() {
        Management management = Management.builder()
                .state(VerificationStatus.IN_PROGRESS)
                .claimedAt(Instant.now().minus(Duration.ofMinutes(3)))
                .expiresAt(System.currentTimeMillis() - 1_000)
                .build();

        assertThatThrownBy(() -> management.takeOverStaleClaim(CLAIM_TIMEOUT)).isInstanceOf(ProcessClosedException.class);
    }

    /**
     * Test case where a completed session with an old claim time should be taken over.
     * Expected result: the takeover is rejected, as the result has already been recorded.
     */
    @Test
    void takeOverStaleClaim_completedSession_throwsProcessClosedException() {
        Management management = openSession(VerificationStatus.SUCCESS, Instant.now().minus(Duration.ofMinutes(3)));

        assertThatThrownBy(() -> management.takeOverStaleClaim(CLAIM_TIMEOUT)).isInstanceOf(ProcessClosedException.class);
        assertThat(management.getState()).isEqualTo(VerificationStatus.SUCCESS);
    }

    private static Management openSession(VerificationStatus state, Instant claimedAt) {
        return Management.builder()
                .state(state)
                .claimedAt(claimedAt)
                .expiresAt(System.currentTimeMillis() + Duration.ofMinutes(15).toMillis())
                .build();
    }
}
