package ch.admin.bj.swiyu.verifier.service.oid4vp;

import ch.admin.bj.swiyu.didresolveradapter.DidResolverException;
import ch.admin.bj.swiyu.sdjwtverifier.SdJwt;
import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationErrorResponseCode;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationException;
import ch.admin.bj.swiyu.verifier.domain.SdJwtVerificationResult;
import ch.admin.bj.swiyu.verifier.domain.VerificationResultData;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.domain.management.ManagementRepository;
import ch.admin.bj.swiyu.verifier.domain.management.VerificationStatus;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlClaim;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlCredential;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlCredentialMeta;
import ch.admin.bj.swiyu.verifier.domain.management.dcql.DcqlQuery;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationDCQLRequestDto;
import ch.admin.bj.swiyu.verifier.dto.VerificationPresentationRejectionDto;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackEventProducer;
import ch.admin.bj.swiyu.verifier.service.management.ManagementMapper;
import ch.admin.bj.swiyu.verifier.service.management.ManagementService;
import ch.admin.bj.swiyu.verifier.service.management.ManagementTransactionalService;
import ch.admin.bj.swiyu.verifier.service.sdjwt.SdJwtVpTokenVerifier;
import ch.admin.bj.swiyu.verifier.service.oid4vp.test.mock.SDJWTCredentialMock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static ch.admin.bj.swiyu.verifier.common.DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT;
import static ch.admin.bj.swiyu.verifier.service.oid4vp.test.mock.SDJWTCredentialMock.getSDClaims;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PresentationVerificationUsecaseTest {

    private PresentationVerificationUsecase presentationVerificationUsecase;
    private CallbackEventProducer callbackEventProducer;
    private Management managementEntity;
    private UUID managementId;
    private SdJwtVpTokenVerifier presentationVerifier;
    private DcqlPresentationVerificationService dcqlPresentationVerificationService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        ManagementRepository managementRepository = mock(ManagementRepository.class);
        ApplicationProperties applicationProperties = mock(ApplicationProperties.class);
        ManagementTransactionalService managementTransactionalService = new ManagementTransactionalService(managementRepository, applicationProperties);
        ManagementService managementService = new ManagementService(
                applicationProperties, managementTransactionalService, Optional.empty(), Optional.empty());

        objectMapper = new ObjectMapper();
        callbackEventProducer = mock(CallbackEventProducer.class);
        presentationVerifier = mock(SdJwtVpTokenVerifier.class);
        dcqlPresentationVerificationService = mock(DcqlPresentationVerificationService.class);

        presentationVerificationUsecase = new PresentationVerificationUsecase(
                callbackEventProducer,
                dcqlPresentationVerificationService,
                managementService
        );

        managementEntity = mock(Management.class);
        managementId = UUID.randomUUID();

        // Default: session is PENDING, not expired → claimSessionForProcessing succeeds
        when(managementRepository.findById(managementId)).thenReturn(Optional.of(managementEntity));
        when(managementEntity.isExpired()).thenReturn(false);
        when(managementEntity.isVerificationPending()).thenReturn(true);
        when(managementEntity.getExpiresAt()).thenReturn(System.currentTimeMillis() + 900_000L);
        when(managementEntity.getId()).thenReturn(managementId);
        when(managementEntity.isProcessStillOpen()).thenReturn(true);
        when(managementEntity.getState()).thenReturn(VerificationStatus.IN_PROGRESS);
    }

    @Test
    void receiveDcqlVerificationPresentation_withoutHolderRequestedHolderBinding_thenSuccess() throws JacksonException {
        var credentialRequestId = "TestIdRequest";
        var dcqlQuery = getDcqlQuery(credentialRequestId, false);
        var vpToken = getVpToken();
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialRequestId, List.of(vpToken)));
        var sdJwt = Mockito.mock(SdJwt.class);
        when(managementEntity.getDcqlQuery()).thenReturn(dcqlQuery);

        // Stub SdjwtPresentationVerifier to return our prepared SdJwt when called from DcqlPresentationVerificationService
        var requestedCredential = dcqlQuery.getCredentials().getFirst();
        when(presentationVerifier.verifySdJwtVpToken(Mockito.eq(vpToken), Mockito.eq(managementEntity), Mockito.eq(requestedCredential.isCryptographicHolderBindingRequired())))
                .thenReturn(SdJwtVerificationResult.builder().sdJwt(sdJwt).build());

        var expectedVerificationData = Map.of(credentialRequestId, List.of(getSDClaims()));
        var expectedVerificationDataJson = objectMapper.writeValueAsString(expectedVerificationData);
        var expectedVerificationResult = VerificationResultData.builder()
            .verifiedResponsesJsonString(expectedVerificationDataJson)
            .build();
        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request)).thenReturn(expectedVerificationResult);

        assertDoesNotThrow(() -> presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));
        verify(managementEntity).verificationDone(expectedVerificationResult);
        verify(callbackEventProducer).produceEvent(managementId);
    }

    @Test
    void receiveVerificationPresentation_clientRejected() {
        VerificationPresentationRejectionDto request = mock(VerificationPresentationRejectionDto.class);
        when(request.getErrorDescription()).thenReturn("User cancelled");

        presentationVerificationUsecase.receiveVerificationPresentationClientRejection(managementId, request);

        verify(managementEntity).verificationFailedDueToClientRejection(request.getErrorDescription(), ManagementMapper.toVerificationErrorResponseCode(request.getError()));
        verify(callbackEventProducer).produceEvent(managementId);
        verify(managementEntity, never()).verificationDone(any());
    }

    /**
     * Reproduces the bug where an unexpected RuntimeException (e.g. a DID resolution failure) thrown
     * from deep within the verification pipeline left the session stuck IN_PROGRESS forever, because
     * only VerificationException/ObjectOptimisticLockingFailureException were caught.
     */
    @Test
    void receiveVerificationPresentationDCQL_unexpectedRuntimeException_marksVerificationFailed() {
        var credentialRequestId = "TestIdRequest";
        var dcqlQuery = getDcqlQuery(credentialRequestId, false);
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialRequestId, List.of(getVpToken())));
        when(managementEntity.getDcqlQuery()).thenReturn(dcqlQuery);
        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request)).thenThrow(new DidResolverException("did resolution failed"));

        assertThrows(DidResolverException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));

        verify(managementEntity).verificationFailed(any(), any());
        verify(callbackEventProducer).produceEvent(managementId);
    }

    /**
     * Simulates a session that is already claimed for the DCQL flow.
     */
    @Test
    void receiveVerificationPresentationDCQL_sessionAlreadyClaimed_thenThrowsProcessClosedException() {
        when(managementEntity.isProcessStillOpen()).thenReturn(false);

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId,
                        new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")))));

        // When not open anymore, the result should not be able to be changed!
        verify(managementEntity, never()).verificationDone(any());
        verify(managementEntity, never()).verificationFailed(any(), any());
        // When processVerificationPresentation is not open anymore, NO callback should be triggered to prevent DoS attacks
        verify(callbackEventProducer, times(0)).produceEvent(any());
    }

    /**
     * Simulates an expired session: entity exists but expiresAt is in the past.
     * claimSessionForProcessing must throw ProcessClosedException.
     */
    @Test
    void receiveVerificationPresentation_sessionExpiredAndDeleted_thenThrowsProcessClosedException() {
        when(managementEntity.isExpired()).thenReturn(true);
        when(managementEntity.isProcessStillOpen()).thenCallRealMethod();

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId,
                        new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")))));

        // When expired the verification is closed and NOTHING should be changing.
        verify(managementEntity, never()).verificationDone(any());
        verify(managementEntity, never()).verificationFailed(any(), any());
        // When processVerificationPresentation is not open anymore, NO callback should be triggered to prevent DoS attacks
        verify(callbackEventProducer, times(0)).produceEvent(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"User declined the verification request", ""})
    @NullSource
    void receiveVerificationPresentationClientRejection_thenSuccess(String errorDescription) {
        VerificationPresentationRejectionDto rejectionRequest = mock(VerificationPresentationRejectionDto.class);
        when(rejectionRequest.getErrorDescription()).thenReturn(errorDescription);

        presentationVerificationUsecase.receiveVerificationPresentationClientRejection(managementId, rejectionRequest);

        verify(managementEntity).verificationFailedDueToClientRejection(rejectionRequest.getErrorDescription(), ManagementMapper.toVerificationErrorResponseCode(rejectionRequest.getError()));
        verify(callbackEventProducer).produceEvent(managementId);
        verify(managementEntity, never()).verificationDone(any());
    }

    @Test
    void receiveVerificationPresentationClientRejection_processClosed_thenThrowsException() {
        when(managementEntity.isExpired()).thenReturn(true);
        when(managementEntity.isProcessStillOpen()).thenReturn(false);
        when(managementEntity.getState()).thenReturn(VerificationStatus.IN_PROGRESS);
        VerificationPresentationRejectionDto rejectionRequest = mock(VerificationPresentationRejectionDto.class);
        when(rejectionRequest.getErrorDescription()).thenReturn("User cancelled");

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationClientRejection(managementId, rejectionRequest));

        verify(callbackEventProducer, never()).produceEvent(managementId);
        verify(managementEntity, never()).verificationFailedDueToClientRejection(any(), any());
    }

    /**
     * Reproduces the same bug as {@link #receiveVerificationPresentationDCQL_unexpectedRuntimeException_marksVerificationFailed()}
     * for the client-rejection flow: an unexpected RuntimeException must mark the session FAILED
     * instead of leaving it stuck IN_PROGRESS.
     */
    @Test
    void receiveVerificationPresentationClientRejection_unexpectedRuntimeException_marksVerificationFailed() {
        VerificationPresentationRejectionDto rejectionRequest = mock(VerificationPresentationRejectionDto.class);
        when(rejectionRequest.getErrorDescription()).thenReturn("User cancelled");
        doThrow(new IllegalStateException("boom")).when(managementEntity).verificationFailedDueToClientRejection(any(), any());

        assertThrows(IllegalStateException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationClientRejection(managementId, rejectionRequest));

        verify(managementEntity).verificationFailed(any(), any());
        verify(callbackEventProducer).produceEvent(managementId);
    }

    @Test
    void receiveVerificationPresentationClientRejection_verificationNotPending_thenThrowsException() {
        when(managementEntity.isVerificationPending()).thenReturn(false);
        when(managementEntity.isProcessStillOpen()).thenReturn(false);
        when(managementEntity.getState()).thenReturn(VerificationStatus.IN_PROGRESS);
        VerificationPresentationRejectionDto rejectionRequest = mock(VerificationPresentationRejectionDto.class);
        when(rejectionRequest.getErrorDescription()).thenReturn("User cancelled");

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationClientRejection(managementId, rejectionRequest));

        verify(callbackEventProducer, never()).produceEvent(managementId);
        verify(managementEntity, never()).verificationFailedDueToClientRejection(any(), any());
    }

    /**
     * REGRESSION — Sequential Replay Attack:
     * <p>
     * Reproduces the original bug where the same VP token could be submitted twice
     * to the same session. Before the fix, both submissions would call
     * {@code verificationSucceeded()} because there was no state guard.
     * <p>
     * After the fix, the second submission sees {@code isVerificationPending() = false}
     * (Hibernate has already committed IN_PROGRESS) and is rejected with
     * {@link ProcessClosedException} — without touching the DB or firing a callback.
     */
    @Test
    void regressionTest_sequentialReplay_secondSubmissionMustBeRejected() {
        var credentialRequestId = "replayCredential";
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialRequestId, List.of("anyToken")));
        var successData = "{\"replayCredential\":[{}]}";
        var verificationResult = VerificationResultData.builder()
            .verifiedResponsesJsonString(successData)
            .build();

        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request)).thenReturn(VerificationResultData.builder().verifiedResponsesJsonString(successData).build());

        // First submission — must succeed and fire callback
        assertDoesNotThrow(() ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));
        verify(managementEntity, times(1)).verificationDone(verificationResult);
        verify(callbackEventProducer, times(1)).produceEvent(managementId);

        // Simulate DB state after first commit: Hibernate has set state = IN_PROGRESS
        when(managementEntity.isProcessStillOpen()).thenReturn(false);

        // Second submission (replay) — must be rejected, no DB write, no callback
        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));// still only 1
        verify(callbackEventProducer, times(1)).produceEvent(managementId); // Still only 1, no additional callbacks have been sent.
    }

    /**
     * REGRESSION — Concurrent Race Condition (TOCTOU):
     * <p>
     * Reproduces the original bug where two threads submitted a VP token for the same
     * session simultaneously. Before the fix, both threads passed the PENDING check
     * and both called {@code verificationSucceeded()}.
     * <p>
     * After the fix, {@code @Version} on {@link Management} causes Hibernate to throw
     * {@code ObjectOptimisticLockingFailureException} for the losing thread at commit time.
     * The {@link CyclicBarrier} forces both threads to the submission point simultaneously.
     */
    @Test
    void regressionTest_concurrentDuplicateSubmission_exactlyOneThreadMustSucceed() throws Exception {
        var credentialRequestId = "raceCredential";
        var request = new VerificationPresentationDCQLRequestDto(Map.of(credentialRequestId, List.of("anyToken")));
        var successData = "{\"raceCredential\":[{}]}";
        var verificationResult = VerificationResultData.builder().verifiedResponsesJsonString(successData).build();

        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request)).thenReturn(VerificationResultData.builder().verifiedResponsesJsonString(successData).build());

        // Simulate Hibernate @Version: first commit succeeds, second throws OptimisticLockException
        var callCount = new AtomicInteger(0);
        doAnswer(inv -> {
            if (callCount.incrementAndGet() > 1) {
                throw new org.springframework.orm.ObjectOptimisticLockingFailureException(Management.class, managementId);
            }
            return null; // first call succeeds
        }).when(managementEntity).claimForProcessing();

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger rejectedCount = new AtomicInteger(0);
        CyclicBarrier startGate = new CyclicBarrier(2);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> threadA = pool.submit(() -> {
                try {
                    startGate.await();
                    presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request);
                    successCount.incrementAndGet();
                } catch (ProcessClosedException | VerificationException e) {
                    rejectedCount.incrementAndGet();
                } catch (Exception e) {
                    rejectedCount.incrementAndGet();
                }
            });
            Future<?> threadB = pool.submit(() -> {
                try {
                    startGate.await();
                    presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request);
                    successCount.incrementAndGet();
                } catch (ProcessClosedException | VerificationException e) {
                    rejectedCount.incrementAndGet();
                } catch (Exception e) {
                    rejectedCount.incrementAndGet();
                }
            });
            threadA.get();
            threadB.get();
        } finally {
            pool.shutdown();
        }

        assertEquals(1, successCount.get(),
                "Exactly one concurrent submission must succeed — before the fix both would succeed");
        assertEquals(1, rejectedCount.get(),
                "Exactly one concurrent submission must be rejected");
        verify(managementEntity, times(1)).verificationDone(verificationResult);
    }

    /**
     * A retry of the wallet takes over a claim left behind by an instance that died while processing
     * the presentation. The presentation is then verified and its result recorded as usual.
     */
    @Test
    void receiveVerificationPresentationDCQL_staleClaim_takesOverAndRecordsResult() {
        var request = new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")));
        var verificationResult = VerificationResultData.builder().verifiedResponsesJsonString("{}").build();
        when(managementEntity.isProcessStillOpen()).thenReturn(false);
        when(managementEntity.hasStaleClaim(any())).thenReturn(true);
        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request)).thenReturn(verificationResult);

        assertDoesNotThrow(() -> presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));

        verify(managementEntity).takeOverStaleClaim(any());
        verify(managementEntity).verificationDone(verificationResult);
        verify(callbackEventProducer).produceEvent(managementId);
    }

    /**
     * A claim within the claim timeout is not taken over: the retry is rejected without processing
     * the presentation or touching the session.
     */
    @Test
    void receiveVerificationPresentationDCQL_claimWithinTimeout_thenThrowsProcessClosedException() {
        var request = new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")));
        when(managementEntity.isProcessStillOpen()).thenReturn(false);
        when(managementEntity.hasStaleClaim(any())).thenReturn(false);

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));

        verify(managementEntity, never()).takeOverStaleClaim(any());
        verify(dcqlPresentationVerificationService, never()).processVerificationPresentation(any(), any());
        verify(callbackEventProducer, never()).produceEvent(any());
    }

    /**
     * Losing finisher: while this thread was verifying, another instance took over its claim and
     * recorded its result first, so the session is no longer IN_PROGRESS. The first result wins: this
     * thread must not overwrite it and must not send a second callback.
     */
    @Test
    void receiveVerificationPresentationDCQL_otherInstanceRecordedResultFirst_thenDiscardsResult() {
        var request = new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")));
        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request))
                .thenReturn(VerificationResultData.builder().verifiedResponsesJsonString("{}").build());
        when(managementEntity.getState()).thenReturn(VerificationStatus.SUCCESS);

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));

        verify(managementEntity, never()).verificationDone(any());
        verify(callbackEventProducer, never()).produceEvent(any());
    }

    /**
     * Losing finisher whose verification failed: the failure must not overwrite the result recorded
     * first by another instance, and the wallet receives a closed-process error.
     */
    @Test
    void receiveVerificationPresentationDCQL_failedAfterOtherInstanceRecordedResult_thenDiscardsFailure() {
        var request = new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")));
        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request))
                .thenThrow(VerificationException.credentialError(VerificationErrorResponseCode.MALFORMED_CREDENTIAL, "malformed"));
        when(managementEntity.getState()).thenReturn(VerificationStatus.SUCCESS);

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));

        verify(managementEntity, never()).verificationFailed(any(), any());
        verify(callbackEventProducer, never()).produceEvent(any());
    }

    /**
     * Losing finisher in a race: both instances loaded the session while IN_PROGRESS and the other one
     * committed its result first, so the commit of this thread fails on the version check.
     */
    @Test
    void receiveVerificationPresentationDCQL_concurrentResultCommittedFirst_thenDiscardsResult() {
        var request = new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")));
        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request))
                .thenReturn(VerificationResultData.builder().verifiedResponsesJsonString("{}").build());
        doThrow(new ObjectOptimisticLockingFailureException(Management.class, managementId))
                .when(managementEntity).verificationDone(any());

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));

        verify(callbackEventProducer, never()).produceEvent(any());
    }

    /**
     * Same race as {@link #receiveVerificationPresentationDCQL_concurrentResultCommittedFirst_thenDiscardsResult()}
     * for a failed verification: the wallet receives a closed-process error instead of an internal error.
     */
    @Test
    void receiveVerificationPresentationDCQL_failureCommittedConcurrently_thenDiscardsFailure() {
        var request = new VerificationPresentationDCQLRequestDto(Map.of("credId", List.of("token")));
        when(dcqlPresentationVerificationService.processVerificationPresentation(managementEntity, request))
                .thenThrow(VerificationException.credentialError(VerificationErrorResponseCode.MALFORMED_CREDENTIAL, "malformed"));
        doThrow(new ObjectOptimisticLockingFailureException(Management.class, managementId))
                .when(managementEntity).verificationFailed(any(), any());

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationDCQL(managementId, request));

        verify(callbackEventProducer, never()).produceEvent(any());
    }

    /**
     * Losing finisher in the client rejection flow: another instance recorded its result first, so the
     * rejection is not recorded and no second callback is sent.
     */
    @Test
    void receiveVerificationPresentationClientRejection_otherInstanceRecordedResultFirst_thenDiscardsRejection() {
        VerificationPresentationRejectionDto rejectionRequest = mock(VerificationPresentationRejectionDto.class);
        when(rejectionRequest.getErrorDescription()).thenReturn("User cancelled");
        when(managementEntity.getState()).thenReturn(VerificationStatus.SUCCESS);

        assertThrows(ProcessClosedException.class, () ->
                presentationVerificationUsecase.receiveVerificationPresentationClientRejection(managementId, rejectionRequest));

        verify(managementEntity, never()).verificationFailedDueToClientRejection(any(), any());
        verify(callbackEventProducer, never()).produceEvent(any());
    }

    // --- helper methods ---

    private String getVpToken() {
        return new SDJWTCredentialMock().createSDJWTMock();
    }

    /**
     * Create a dcql query matching the default vp token
     */
    private DcqlQuery getDcqlQuery(String dcqlCredentialId, boolean requireCryptographicHolderBinding) {
        var requestedCredential = DcqlCredential.builder()
            .id(dcqlCredentialId)
            .format(DC_SD_JWT_CREDENTIAL_FORMAT)
            .meta(new DcqlCredentialMeta(null, List.of(SDJWTCredentialMock.DEFAULT_VCT), null))
            .claims(List.of(
                        new DcqlClaim(null, List.of("birthdate"), null),
                        new DcqlClaim(null, List.of("last_name"), null)))
            .requireCryptographicHolderBinding(requireCryptographicHolderBinding)
            .multiple(false)
            .build();
        return new DcqlQuery(List.of(requestedCredential), null);
    }
}