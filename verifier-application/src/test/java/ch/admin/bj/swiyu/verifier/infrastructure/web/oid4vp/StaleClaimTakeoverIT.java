package ch.admin.bj.swiyu.verifier.infrastructure.web.oid4vp;

import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationErrorResponseCode;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationException;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.service.management.ManagementTransactionalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static ch.admin.bj.swiyu.verifier.VerificationManagementSeeder.FIXTURES;
import static ch.admin.bj.swiyu.verifier.domain.management.VerificationStatus.FAILED;
import static ch.admin.bj.swiyu.verifier.domain.management.VerificationStatus.IN_PROGRESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED_VALUE;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies that a verification left {@code IN_PROGRESS} by an instance that died while processing a presentation
 * can be completed by a retry of the wallet once the claim is older than {@code VERIFICATION_CLAIM_TIMEOUT_SEC}, and
 * that taking over a claim is safe across instances sharing the database.
 * <p>
 * The instance that died is simulated by claiming the session through the service without ever recording a result.
 * The age of a claim is set directly in the database, so the tests do not depend on the configured timeout.
 */
class StaleClaimTakeoverIT extends AbstractVerificationControllerIT {

    private static final String REJECTION_DESCRIPTION = "User declined the verification request";

    @Autowired
    private ManagementTransactionalService managementTransactionalService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /**
     * A claim older than the claim timeout is taken over by the retry of the wallet.
     * <p>
     * Expected: HTTP 200, and the verification is completed with the result of the retry instead of staying
     * {@code IN_PROGRESS} until it expires.
     */
    @Test
    void givenClaimOlderThanTimeout_whenWalletRetries_thenVerificationCompletes() throws Exception {
        // GIVEN
        var id = FIXTURES.secured();
        managementTransactionalService.claimSessionForProcessing(id);
        makeClaimStale(id);

        // WHEN / THEN
        postRejection(id).andExpect(status().isOk());

        var management = managementEntityRepository.findById(id).orElseThrow();
        assertThat(management.getState()).isEqualTo(FAILED);
        assertThat(management.getWalletResponse().errorDescription()).isEqualTo(REJECTION_DESCRIPTION);
    }

    /**
     * A claim within the claim timeout belongs to an instance that may still be processing the presentation.
     * <p>
     * Expected: HTTP 410, and the session stays {@code IN_PROGRESS} with its original claim.
     */
    @Test
    void givenClaimWithinTimeout_whenWalletRetries_thenGoneAndClaimKept() throws Exception {
        // GIVEN
        var id = FIXTURES.secured();
        managementTransactionalService.claimSessionForProcessing(id);
        var claimedAt = managementEntityRepository.findById(id).orElseThrow().getClaimedAt();

        // WHEN / THEN
        postRejection(id).andExpect(status().isGone());

        var management = managementEntityRepository.findById(id).orElseThrow();
        assertThat(management.getState()).isEqualTo(IN_PROGRESS);
        assertThat(management.getClaimedAt()).isNotNull().isEqualTo(claimedAt);
    }

    /**
     * Two instances take over the same stale claim at the same time: both load the session before either has
     * committed.
     * <p>
     * Expected: the instance committing second fails on the optimistic locking version check, so only one of them
     * holds the claim.
     */
    @Test
    void givenStaleClaim_whenTwoInstancesTakeOverConcurrently_thenOnlyFirstCommitSucceeds() {
        // GIVEN
        var id = FIXTURES.secured();
        managementTransactionalService.claimSessionForProcessing(id);
        makeClaimStale(id);
        var otherInstance = new TransactionTemplate(transactionManager);
        otherInstance.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // WHEN / THEN
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            managementTransactionalService.claimSessionForProcessing(id);
            // The other instance takes over the claim as well and commits first
            otherInstance.executeWithoutResult(otherStatus -> managementTransactionalService.claimSessionForProcessing(id));
        })).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        assertThat(managementEntityRepository.findById(id).orElseThrow().hasStaleClaim(claimTimeout())).isFalse();
    }

    /**
     * After a takeover, the previous holder turns out to be alive and records its result before the instance that
     * took over its claim.
     * <p>
     * Expected: the first result recorded wins; the later one is rejected as the process is closed.
     */
    @Test
    void givenTakenOverClaim_whenPreviousHolderRecordsResultFirst_thenLaterResultIsRejected() {
        // GIVEN
        var id = FIXTURES.secured();
        managementTransactionalService.claimSessionForProcessing(id);
        makeClaimStale(id);
        managementTransactionalService.claimSessionForProcessing(id);

        // WHEN
        managementTransactionalService.markVerificationException(id, malformedCredential("recorded by the previous holder"));

        // THEN
        assertThatThrownBy(() -> managementTransactionalService.markVerificationException(id,
                malformedCredential("recorded after the takeover")))
                .isInstanceOf(ProcessClosedException.class);

        Management management = managementEntityRepository.findById(id).orElseThrow();
        assertThat(management.getState()).isEqualTo(FAILED);
        assertThat(management.getWalletResponse().errorDescription()).isEqualTo("recorded by the previous holder");
    }

    private ResultActions postRejection(UUID id) throws Exception {
        return mockMvc.perform(post(RESPONSE_DATA_URI_FORMAT.formatted(id))
                .contentType(APPLICATION_FORM_URLENCODED_VALUE)
                .formField("state", id.toString())
                .formField("error", "access_denied")
                .formField("error_description", REJECTION_DESCRIPTION));
    }

    /**
     * Moves the claim time of the given session back to just beyond the claim timeout.
     */
    private void makeClaimStale(UUID id) {
        var staleClaimedAt = Instant.now().minus(claimTimeout()).minusSeconds(1);
        jdbcTemplate.update("UPDATE management SET claimed_at = ? WHERE id = ?", Timestamp.from(staleClaimedAt), id);
    }

    private Duration claimTimeout() {
        return Duration.ofSeconds(applicationProperties.getVerificationClaimTimeoutSeconds());
    }

    private static VerificationException malformedCredential(String description) {
        return VerificationException.credentialError(VerificationErrorResponseCode.MALFORMED_CREDENTIAL, description);
    }
}
