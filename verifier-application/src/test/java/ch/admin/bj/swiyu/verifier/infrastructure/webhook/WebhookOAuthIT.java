package ch.admin.bj.swiyu.verifier.infrastructure.webhook;


import ch.admin.bj.swiyu.verifier.PostgreSQLContainerInitializer;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEventRepository;
import ch.admin.bj.swiyu.verifier.infrastructure.config.WebhookClientConfiguration;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackEventProducer;
import ch.admin.bj.swiyu.verifier.service.webhook.WebhookEventProcessor;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.test.context.*;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that webhook callbacks are authorized with an OAuth2 client_credentials access token
 * ({@code webhook.auth.type=OAUTH2}).
 */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgreSQLContainerInitializer.class)
// Effectively disables the periodic background tick
@TestPropertySource(properties = "webhook.callback-interval=3600000")
class WebhookOAuthIT {
    static final String ACCESS_TOKEN_1 = "access-token-1";
    static final String ACCESS_TOKEN_2 = "access-token-2";
    private static final long REQUEST_TIMEOUT_MS = 2_000L;
    private static final long REQUEST_ABSENT_TIMEOUT_MS = 300L;
    private static final NonBlockingQueueDispatcher dispatcher = new NonBlockingQueueDispatcher();
    private static MockWebServer mockWebServer;
    @Autowired
    private WebhookEventProcessor webhookEventProcessor;
    @Autowired
    private CallbackEventProducer webhookEventProducer;
    @Autowired
    private CallbackEventRepository callbackEventRepository;
    @Autowired
    private OAuth2AuthorizedClientService authorizedClientService;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        mockWebServer = new MockWebServer();
        try {
            mockWebServer.start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        mockWebServer.setDispatcher(dispatcher);

        registry.add("webhook.callback-uri", () -> mockWebServer.url("/callback").toString());
        registry.add("webhook.auth.type", () -> "OAUTH2");
        registry.add("webhook.auth.oauth2.registration-id", () -> "test");
        registry.add("spring.security.oauth2.client.registration.test.provider", () -> "test");
        registry.add("spring.security.oauth2.client.registration.test.client-id", () -> "issuer-client");
        registry.add("spring.security.oauth2.client.registration.test.client-secret", () -> "issuer-secret");
        registry.add("spring.security.oauth2.client.registration.test.authorization-grant-type", () -> "client_credentials");
        registry.add("spring.security.oauth2.client.provider.test.token-uri", () -> mockWebServer.url("/token").toString());
    }

    @AfterAll
    static void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    private static MockResponse tokenResponse(String accessToken) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""
                        {"access_token":"%s","token_type":"Bearer","expires_in":3600}
                        """.formatted(accessToken));
    }

    private static RecordedRequest takeRequest() throws InterruptedException {
        return mockWebServer.takeRequest(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private static void drainRequests() throws InterruptedException {
        //noinspection StatementWithEmptyBody
        while (mockWebServer.takeRequest(0, TimeUnit.MILLISECONDS) != null) {
            // drain pending recorded requests
        }
    }

    @BeforeEach
    void cleanUp() throws InterruptedException {
        callbackEventRepository.deleteAll();
        // The authorized client cache is shared across test methods within the application context.
        authorizedClientService.removeAuthorizedClient("test", WebhookClientConfiguration.OAUTH2_SERVICE_PRINCIPAL);
        dispatcher.clear();
        drainRequests();
    }

    @Test
    void sendsCallbackWithClientCredentialsAccessToken() throws Exception {
        dispatcher.enqueue(tokenResponse(ACCESS_TOKEN_1));
        dispatcher.enqueue(new MockResponse().setResponseCode(200));

        webhookEventProducer.produceEvent(UUID.randomUUID());
        webhookEventProcessor.triggerProcessCallback();

        var tokenRequest = takeRequest();
        assertThat(tokenRequest).isNotNull();
        assertThat(tokenRequest.getPath()).isEqualTo("/token");
        assertThat(tokenRequest.getBody().readUtf8()).contains("grant_type=client_credentials");
        assertThat(tokenRequest.getHeader("Authorization")).startsWith("Basic ");

        var callbackRequest = takeRequest();
        assertThat(callbackRequest).isNotNull();
        assertThat(callbackRequest.getPath()).isEqualTo("/callback");
        assertThat(callbackRequest.getHeader("Authorization")).isEqualTo("Bearer " + ACCESS_TOKEN_1);
        assertThat(callbackEventRepository.count()).isZero();
    }

    @Test
    void reusesCachedAccessTokenForSubsequentCallbacks() throws Exception {
        dispatcher.enqueue(tokenResponse(ACCESS_TOKEN_1));
        dispatcher.enqueue(new MockResponse().setResponseCode(200));
        dispatcher.enqueue(new MockResponse().setResponseCode(200));

        webhookEventProducer.produceEvent(UUID.randomUUID());
        webhookEventProducer.produceEvent(UUID.randomUUID());
        webhookEventProcessor.triggerProcessCallback();

        assertThat(takeRequest().getPath()).isEqualTo("/token");
        assertThat(takeRequest().getHeader("Authorization")).isEqualTo("Bearer " + ACCESS_TOKEN_1);
        assertThat(takeRequest().getHeader("Authorization")).isEqualTo("Bearer " + ACCESS_TOKEN_1);
        assertThat(mockWebServer.takeRequest(REQUEST_ABSENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isNull();
        assertThat(callbackEventRepository.count()).isZero();
    }

    @Test
    void keepsEventWhenTokenEndpointFails() throws Exception {
        dispatcher.enqueue(new MockResponse().setResponseCode(500));

        webhookEventProducer.produceEvent(UUID.randomUUID());
        webhookEventProcessor.triggerProcessCallback();

        var tokenRequest = takeRequest();
        assertThat(tokenRequest).isNotNull();
        assertThat(tokenRequest.getPath()).isEqualTo("/token");
        assertThat(mockWebServer.takeRequest(REQUEST_ABSENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isNull();
        assertThat(callbackEventRepository.count()).isEqualTo(1);
    }

    @Test
    void refreshesTokenAndRetriesOnceOnUnauthorized() throws Exception {
        dispatcher.enqueue(tokenResponse(ACCESS_TOKEN_1));
        dispatcher.enqueue(new MockResponse().setResponseCode(401));
        dispatcher.enqueue(tokenResponse(ACCESS_TOKEN_2));
        dispatcher.enqueue(new MockResponse().setResponseCode(200));

        webhookEventProducer.produceEvent(UUID.randomUUID());
        webhookEventProcessor.triggerProcessCallback();

        assertThat(takeRequest().getPath()).isEqualTo("/token");
        var firstCallback = takeRequest();
        assertThat(firstCallback.getHeader("Authorization")).isEqualTo("Bearer " + ACCESS_TOKEN_1);
        assertThat(takeRequest().getPath()).isEqualTo("/token");
        var retriedCallback = takeRequest();
        assertThat(retriedCallback.getHeader("Authorization")).isEqualTo("Bearer " + ACCESS_TOKEN_2);
        assertThat(callbackEventRepository.count()).isZero();
    }

    /**
     * Serves queued responses like {@link okhttp3.mockwebserver.QueueDispatcher}, but answers with
     * {@code 404} instead of blocking when the queue is empty. This keeps the scheduler's startup
     * tick (which may run before a test enqueues its responses) from consuming test responses.
     */
    private static final class NonBlockingQueueDispatcher extends Dispatcher {
        private final BlockingQueue<MockResponse> responses = new LinkedBlockingQueue<>();

        void enqueue(MockResponse response) {
            responses.add(response);
        }

        void clear() {
            responses.clear();
        }

        @Override
        public MockResponse dispatch(RecordedRequest request) {
            var response = responses.poll();
            return response != null ? response : new MockResponse().setResponseCode(404);
        }
    }
}
