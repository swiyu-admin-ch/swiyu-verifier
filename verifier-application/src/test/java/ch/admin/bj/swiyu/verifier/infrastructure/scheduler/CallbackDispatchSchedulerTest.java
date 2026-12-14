package ch.admin.bj.swiyu.verifier.infrastructure.scheduler;

import ch.admin.bj.swiyu.verifier.common.config.WebhookProperties;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEvent;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEventRepository;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackEventProducer;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.nio.channels.ClosedChannelException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class CallbackDispatchSchedulerTest {
    @Mock
    private WebhookProperties webhookProperties;
    @Mock
    private CallbackEventRepository callbackEventRepository;
    @Mock
    private WebClient webClient;
    @Mock
    private WebClient.RequestBodyUriSpec requestBodyUriSpec;
    @Mock
    private WebClient.RequestBodySpec requestBodySpec;
    @Mock
    private WebClient.ResponseSpec responseSpec;
    @Mock
    private WebClient.RequestHeadersSpec requestHeadersSpec;
    @Mock
    private PlatformTransactionManager transactionManager;

    @InjectMocks
    private CallbackEventProducer callbackEventProducer;

    private CallbackDispatchScheduler callbackDispatchScheduler;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(webhookProperties.getCallbackUri()).thenReturn("http://test/callback");
        when(webhookProperties.getApiKeyHeader()).thenReturn("x-api-key");
        when(webhookProperties.getApiKeyValue()).thenReturn("secret");
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(webClient.post()).thenReturn(requestBodyUriSpec);
        when(requestBodyUriSpec.uri(anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.header(anyString(), anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.contentType(MediaType.APPLICATION_JSON)).thenReturn(requestBodySpec);
        when(requestBodySpec.bodyValue(any(Object.class))).thenReturn(requestHeadersSpec);
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);

        callbackDispatchScheduler = new CallbackDispatchScheduler(
                webhookProperties, callbackEventRepository, webClient, transactionManager);
    }

    @Test
    void produceEvent_savesEvent() {
        UUID id = UUID.randomUUID();
        callbackEventProducer.produceEvent(id);
        verify(callbackEventRepository).save(any(CallbackEvent.class));
    }

    /**
     * this test verifies that the triggerProcessCallback method sends the callback event.
     * The event must be deleted from the outbox.
     */
    @Test
    void triggerProcessCallback_sendsAndDeletesEvent() {
        CallbackEvent event = pendingEvents(1).getFirst();
        when(responseSpec.toBodilessEntity()).thenReturn(Mono.empty());

        callbackDispatchScheduler.triggerProcessCallback();

        verify(webClient).post();
        verify(requestBodySpec).header("x-api-key", "secret");
        verify(callbackEventRepository).delete(event);
    }

    /**
     * Every event is sent and deleted in its own transaction, which is committed before the next event is sent.
     * A later failure can therefore not undo the delivery of an earlier event.
     */
    @Test
    void triggerProcessCallback_multipleEvents_commitsEachEventBeforeSendingTheNext() {
        List<CallbackEvent> events = pendingEvents(2);
        when(responseSpec.toBodilessEntity()).thenReturn(Mono.empty());

        callbackDispatchScheduler.triggerProcessCallback();

        var inOrder = inOrder(transactionManager, requestBodySpec, callbackEventRepository);
        for (CallbackEvent event : events) {
            inOrder.verify(transactionManager).getTransaction(argThat(definition ->
                    definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW));
            inOrder.verify(callbackEventRepository).findByIdForDelivery(event.getId());
            inOrder.verify(requestBodySpec).bodyValue(CallbackMapper.toWebhookCallbackDto(event));
            inOrder.verify(callbackEventRepository).delete(event);
            inOrder.verify(transactionManager).commit(any());
        }
        verify(transactionManager, never()).rollback(any());
    }

    /**
     * This test verifies that if the endpoint answers with an HTTP error, the event is not deleted, to be retried
     * at a later point, and the following events are still sent.
     */
    @Test
    void triggerProcessCallback_httpErrorResponse_keepsEventAndContinuesWithNextEvent() {
        List<CallbackEvent> events = pendingEvents(2);
        when(responseSpec.toBodilessEntity()).thenReturn(
                Mono.error(WebClientResponseException.create(500, "Internal Server Error", null, null, null)),
                Mono.empty()
        );

        callbackDispatchScheduler.triggerProcessCallback();

        verify(callbackEventRepository, never()).delete(events.get(0));
        verify(callbackEventRepository).delete(events.get(1));
    }

    /**
     * Connection level errors (e.g. connection refused) must not escape the scheduler. The round stops at the
     * failing event: it and all younger events are kept and not sent in this round.
     */
    @Test
    void triggerProcessCallback_connectionError_stopsRoundAndKeepsRemainingEvents() {
        List<CallbackEvent> events = pendingEvents(3);
        when(responseSpec.toBodilessEntity()).thenReturn(
                Mono.empty(),
                Mono.error(new WebClientRequestException(
                        new ClosedChannelException(),
                        HttpMethod.POST,
                        URI.create("http://test/callback"),
                        new HttpHeaders()))
        );

        callbackDispatchScheduler.triggerProcessCallback();

        verify(callbackEventRepository).delete(events.get(0));
        verify(callbackEventRepository, never()).delete(events.get(1));
        verify(callbackEventRepository, never()).findByIdForDelivery(events.get(2).getId());
        verify(webClient, times(2)).post();
    }

    /**
     * An event that is locked by another instance, or was already delivered, is skipped without being sent.
     */
    @Test
    void triggerProcessCallback_eventLockedElsewhere_skipsEventAndContinues() {
        List<CallbackEvent> events = pendingEvents(2);
        when(callbackEventRepository.findByIdForDelivery(events.get(0).getId())).thenReturn(Optional.empty());
        when(responseSpec.toBodilessEntity()).thenReturn(Mono.empty());

        callbackDispatchScheduler.triggerProcessCallback();

        verify(requestBodySpec, never()).bodyValue(CallbackMapper.toWebhookCallbackDto(events.get(0)));
        verify(callbackEventRepository, never()).delete(events.get(0));
        verify(callbackEventRepository).delete(events.get(1));
    }

    @Test
    void triggerProcessCallback_noCallbackUri_doesNothing() {
        when(webhookProperties.getCallbackUri()).thenReturn(" ");

        callbackDispatchScheduler.triggerProcessCallback();

        verifyNoInteractions(callbackEventRepository, webClient, transactionManager);
    }

    private List<CallbackEvent> pendingEvents(int count) {
        var now = Instant.now();
        List<CallbackEvent> events = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            CallbackEvent event = CallbackEvent.builder()
                    .id(UUID.randomUUID())
                    .verificationId(UUID.randomUUID())
                    .timestamp(now.plusSeconds(i))
                    .build();
            when(callbackEventRepository.findByIdForDelivery(event.getId())).thenReturn(Optional.of(event));
            events.add(event);
        }
        when(callbackEventRepository.findAllIdsOrderByTimestamp())
                .thenReturn(events.stream().map(CallbackEvent::getId).toList());
        return events;
    }
}
