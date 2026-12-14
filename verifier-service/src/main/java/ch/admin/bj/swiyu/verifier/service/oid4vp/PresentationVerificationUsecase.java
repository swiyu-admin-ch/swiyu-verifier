package ch.admin.bj.swiyu.verifier.service.oid4vp;

import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationException;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationDCQLRequestDto;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationRejectionDto;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationResponseDto;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackEventProducer;
import ch.admin.bj.swiyu.verifier.service.management.ManagementService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.util.UUID;

import static ch.admin.bj.swiyu.verifier.common.exception.VerificationException.submissionErrorV1;

@Slf4j
@Service
@AllArgsConstructor
public class PresentationVerificationUsecase {

    private final CallbackEventProducer callbackEventProducer;
    private final DcqlPresentationVerificationService dcqlPresentationVerificationService; // use case injection
    private final ManagementService managementService;


    /**
     * Validates the presentation request when the client / wallet rejects the verification.
     * <p>
     * Behaviour on errors:
     * <ul>
     *   <li>If the process is already closed (expired or not pending), a {@link ProcessClosedException}
     *       is thrown and the verification result is not changed.</li>
     *   <li>On {@link VerificationException} while marking the process as failed, the entity is updated
     *       via {@code managementEntity.verificationFailed(...)} and the exception is rethrown unchanged
     *       (v2 error structure).</li>
     *   <li>If the session is claimed concurrently by another thread ({@link ObjectOptimisticLockingFailureException}),
     *       the entity is left untouched and a {@link ProcessClosedException} is thrown instead.</li>
     *   <li>If another instance took over the claim of this thread as stale and recorded its result first, the
     *       result of this thread is discarded and a {@link ProcessClosedException} is thrown.</li>
     *   <li>On any other unexpected {@link RuntimeException}, the entity is marked as failed via
     *       {@code managementEntity.verificationFailed(...)} (wrapping the cause as a {@link VerificationException}
     *       server error) so the session is never left stuck IN_PROGRESS, and the original exception is rethrown.</li>
     *   <li>In the happy path, the management entity is marked as failed due to client rejection without
     *       throwing an exception to the caller.</li>
     *   <li>A callback event is produced to signal completion whenever this thread recorded the result.</li>
     * </ul>
     *
     * @param managementEntityId the id of the Management
     * @param rejection          the presentation rejection request from the client
     * @return the {@link VerificationPresentationResponseDto} to be sent to the wallet
     */
    public VerificationPresentationResponseDto receiveVerificationPresentationClientRejection(UUID managementEntityId, VerificationPresentationRejectionDto rejection) {
        log.debug("Processing rejection for request_id: {}", managementEntityId);

        // Flag, to know if WE are allowed to fire the event in the finally block
        boolean isSessionClaimedByThisThread = false;

        try {
            // 1. Atomically claim the session: PENDING → IN_PROGRESS, or take over a stale claim (TOCTOU-safe)
            managementService.claimSessionForProcessing(managementEntityId);
            isSessionClaimedByThisThread = true;
            // 2. Mark as failed due to client rejection in its own short-lived transaction
            return managementService.markVerificationFailedDueToClientRejection(managementEntityId, rejection);
        } catch (VerificationException e) {
            // 2a. Persist failed verification result in a dedicated short transaction
            if (!tryMarkVerificationFailed(managementEntityId, e)) {
                isSessionClaimedByThisThread = false;
                throw new ProcessClosedException();
            }
            log.debug("Saved failed verification result for {}", managementEntityId);


            //PMD: rethrow since client gets notified of the error (v2 structure)
            throw e; // NOPMD - ExceptionAsFlowControl
        } catch (ObjectOptimisticLockingFailureException e) {
            // 2b. Another thread is already working! We don't touch the database, that thread owns the state.
            isSessionClaimedByThisThread = false;
            log.warn("Concurrent submission rejected for session {}", managementEntityId);
            throw new ProcessClosedException();
        } catch (ProcessClosedException e) {
            // 2c. Session was already closed (expired/not pending) before we could claim it, or another instance
            // took over our stale claim and recorded its result first - not our state to touch
            isSessionClaimedByThisThread = false;
            throw e; // NOPMD - ExceptionAsFlowControl
        } catch (RuntimeException e) {
            // 2d. Any other unexpected error must not leave the session stuck IN_PROGRESS
            log.error("Unexpected error while processing client rejection for {}", managementEntityId, e);
            if (!tryMarkVerificationFailed(managementEntityId,
                    VerificationException.serverError(e, "Unexpected error while processing client rejection: " + e.getMessage()))) {
                isSessionClaimedByThisThread = false;
                throw new ProcessClosedException();
            }
            throw e;
        } finally {
            // 3. Notify Business Verifier that this verification is done (non-transactional)
            if (isSessionClaimedByThisThread) {
                callbackEventProducer.produceEvent(managementEntityId);
            }
        }
    }

    /**
     * Validates the DCQL-based presentation request with VP token as object.
     * <p>
     * This method is used for the DCQL flow
     * <ul>
     *   <li>On {@link VerificationException}, the management entity is marked as failed via
     *       {@code managementEntity.verificationFailed(...)}.</li>
     *   <li>The exception is then wrapped using {@link VerificationException#submissionErrorV1} to
     *       convert it into the legacy v1 error representation before being rethrown. This ensures
     *       backward-compatible error contracts for DCQL endpoints.</li>
     *   <li>On any other unexpected {@link RuntimeException}, the entity is marked as failed via
     *       {@code managementEntity.verificationFailed(...)} (wrapping the cause as a {@link VerificationException}
     *       server error) so the session is never left stuck IN_PROGRESS, and the original exception is rethrown
     *       unchanged.</li>
     *   <li>If another instance took over the claim of this thread as stale and recorded its result first, the
     *       result of this thread is discarded and a {@link ProcessClosedException} is thrown.</li>
     *   <li>Whenever this thread recorded the result (success or failure), a callback event is produced via
     *       {@link CallbackEventProducer#produceEvent(java.util.UUID)} to notify the business verifier
     *       that the DCQL verification attempt is finished.</li>
     * </ul>
     *
     * @param managementEntityId the id of the Management
     * @param request            the DCQL presentation request to verify
     * @return the {@link VerificationPresentationResponseDto} to be sent to the wallet
     */
    public VerificationPresentationResponseDto receiveVerificationPresentationDCQL(UUID managementEntityId, VerificationPresentationDCQLRequestDto request) {
        log.debug("Processing DCQL presentation for request_id: {}", managementEntityId);

        // Flag, to know if WE are allowed to fire the event in the finally block
        boolean isSessionClaimedByThisThread = false;

        try {
            // 1. Atomically claim the session: PENDING → IN_PROGRESS, or take over a stale claim (TOCTOU-safe)
            Management managementEntity = managementService.claimSessionForProcessing(managementEntityId);
            isSessionClaimedByThisThread = true;
            // 2. Perform the potentially long‑running remote/DCQL verification outside of any DB transaction
            log.debug("Starting DCQL submission verification for {}", managementEntityId);
            var credentialVerificationData = dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request);
            log.trace("DCQL submission verification completed for {}", managementEntityId);

            // 3a. Persist completed verification result in a dedicated short transaction
            var responseDto = managementService.markVerificationDone(managementEntityId, credentialVerificationData);
            log.debug("Saved successful DCQL verification result for {}", managementEntityId);

            return responseDto;
        } catch (VerificationException e) {
            // 3b. Persist failed verification result in a dedicated short transaction
            if (!tryMarkVerificationFailed(managementEntityId, e)) {
                isSessionClaimedByThisThread = false;
                throw new ProcessClosedException();
            }
            log.debug("Saved failed DCQL verification result for {}", managementEntityId);

            // PMD: we intentionally convert v2 -> v1 error contract here
            throw submissionErrorV1(e, e.getErrorResponseCode(), e.getErrorDescription()); // NOPMD - ExceptionAsFlowControl - rethrow as v1
        } catch (ObjectOptimisticLockingFailureException e) {
            // 3c. Another thread is already working!
            // We don't touch the database. We only report the error to the client.
            isSessionClaimedByThisThread = false;
            log.warn("Concurrent submission rejected for session {}", managementEntityId);
            throw new ProcessClosedException();
        } catch (ProcessClosedException e) {
            // 3d. Session was already closed (expired/not pending) before we could claim it, or another instance
            // took over our stale claim and recorded its result first - not our state to touch
            isSessionClaimedByThisThread = false;
            throw e; // NOPMD - ExceptionAsFlowControl
        } catch (RuntimeException e) {
            // 3e. Any other unexpected error must not leave the session stuck IN_PROGRESS
            log.error("Unexpected error during DCQL verification for {}", managementEntityId, e);
            if (!tryMarkVerificationFailed(managementEntityId,
                    VerificationException.serverError(e, "Unexpected error during DCQL presentation verification: " + e.getMessage()))) {
                isSessionClaimedByThisThread = false;
                throw new ProcessClosedException();
            }
            throw e;
        } finally {
            // 4. Notify Business Verifier that this verification is done (non-transactional)
            if (isSessionClaimedByThisThread) {
                callbackEventProducer.produceEvent(managementEntityId);
            }
        }
    }

    /**
     * Persists a failed verification result, unless the session is no longer in progress, e.g. because
     * another instance took over the claim of this thread as stale and recorded its result first. The first
     * result recorded wins, so the result of this thread is discarded in that case.
     *
     * @param managementEntityId the id of the Management
     * @param e                  the error to record
     * @return {@code true} if the failure was recorded, {@code false} if the session was no longer in progress or
     * was updated concurrently
     */
    private boolean tryMarkVerificationFailed(UUID managementEntityId, VerificationException e) {
        try {
            managementService.markVerificationFailed(managementEntityId, e);
            return true;
        } catch (ProcessClosedException | ObjectOptimisticLockingFailureException ex) {
            log.warn("Did not record the failed verification result for session {}, as it is no longer in progress "
                    + "or was updated concurrently", managementEntityId);
            return false;
        }
    }
}
