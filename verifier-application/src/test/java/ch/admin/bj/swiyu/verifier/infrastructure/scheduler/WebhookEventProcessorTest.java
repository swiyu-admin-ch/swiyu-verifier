package ch.admin.bj.swiyu.verifier.infrastructure.scheduler;

import ch.admin.bj.swiyu.verifier.common.config.WebhookProperties;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEvent;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEventRepository;
import ch.admin.bj.swiyu.verifier.infrastructure.webhook.BasicApiKeyAuthenticator;
import ch.admin.bj.swiyu.verifier.infrastructure.webhook.WebhookEventProcessor;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackEventProducer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class WebhookEventProcessorTest {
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

    @InjectMocks
    private CallbackEventProducer callbackEventProducer;

    private WebhookEventProcessor webhookEventProcessor;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(webhookProperties.getCallbackUri()).thenReturn("http://test/callback");
        when(webhookProperties.getApiKeyHeader()).thenReturn("x-api-key");
        when(webhookProperties.getApiKeyValue()).thenReturn("secret");

        webhookEventProcessor = new WebhookEventProcessor(webhookProperties, callbackEventRepository, webClient, new BasicApiKeyAuthenticator("x-api-key", "secret"));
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
        CallbackEvent event = CallbackEvent.builder()
                .id(UUID.randomUUID())
                .verificationId(UUID.randomUUID())
                .timestamp(Instant.now())
                .build();
        when(callbackEventRepository.findAll()).thenReturn(List.of(event));
        when(webClient.post()).thenReturn(requestBodyUriSpec);
        when(requestBodyUriSpec.uri(anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.header(anyString(), anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.contentType(MediaType.APPLICATION_JSON)).thenReturn(requestBodySpec);
        when(requestBodySpec.bodyValue(any(Object.class))).thenReturn(requestHeadersSpec);
        when(requestBodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.toBodilessEntity()).thenReturn(Mono.empty());
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);
        when(requestHeadersSpec.header(anyString(), anyString())).thenReturn(requestHeadersSpec);

        webhookEventProcessor.triggerProcessCallback();

        verify(webClient).post();
        verify(callbackEventRepository).delete(event);
    }

    /**
     * This test verifies that if the WebClient throws an exception.
     * The event is not deleted, to be retried at a later point.
     */
    @Test
    void triggerProcessCallback_handlesWebClientException() {
        CallbackEvent event = CallbackEvent.builder()
                .id(UUID.randomUUID())
                .verificationId(UUID.randomUUID())
                .timestamp(Instant.now())
                .build();
        when(callbackEventRepository.findAll()).thenReturn(List.of(event));
        when(webClient.post()).thenReturn(requestBodyUriSpec);
        when(requestBodyUriSpec.uri(anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.header(anyString(), anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.contentType(MediaType.APPLICATION_JSON)).thenReturn(requestBodySpec);
        when(requestBodySpec.bodyValue(any(Object.class))).thenReturn(requestHeadersSpec);
        when(requestBodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.toBodilessEntity()).thenReturn(
                Mono.error(WebClientResponseException.create(500, "Internal Server Error", null, null, null))
        );
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);
        when(requestHeadersSpec.header(anyString(), anyString())).thenReturn(requestHeadersSpec);

        webhookEventProcessor.triggerProcessCallback();

        verify(callbackEventRepository, never()).delete(event);
    }

    /**
     * Connection level errors (e.g. connection refused) must not escape the scheduler.
     * The failing event is kept and the following events are still processed.
     */
    @Test
    void triggerProcessCallback_handlesConnectionError_andContinuesWithNextEvent() {
        CallbackEvent failing = CallbackEvent.builder()
                .id(UUID.randomUUID())
                .verificationId(UUID.randomUUID())
                .timestamp(Instant.now())
                .build();
        CallbackEvent succeeding = CallbackEvent.builder()
                .id(UUID.randomUUID())
                .verificationId(UUID.randomUUID())
                .timestamp(Instant.now())
                .build();
        when(callbackEventRepository.findAll()).thenReturn(List.of(failing, succeeding));
        when(webClient.post()).thenReturn(requestBodyUriSpec);
        when(requestBodyUriSpec.uri(anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.header(anyString(), anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.contentType(MediaType.APPLICATION_JSON)).thenReturn(requestBodySpec);
        when(requestBodySpec.bodyValue(any(Object.class))).thenReturn(requestHeadersSpec);
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.toBodilessEntity()).thenReturn(
                Mono.error(new WebClientRequestException(
                        new java.nio.channels.ClosedChannelException(),
                        org.springframework.http.HttpMethod.POST,
                        java.net.URI.create("http://test/callback"),
                        new org.springframework.http.HttpHeaders())),
                Mono.empty()
        );
        when(requestHeadersSpec.header(anyString(), anyString())).thenReturn(requestHeadersSpec);

        webhookEventProcessor.triggerProcessCallback();

        verify(callbackEventRepository, never()).delete(failing);
        verify(callbackEventRepository).delete(succeeding);
    }
}