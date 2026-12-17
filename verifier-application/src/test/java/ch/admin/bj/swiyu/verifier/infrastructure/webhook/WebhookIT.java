package ch.admin.bj.swiyu.verifier.infrastructure.webhook;

import ch.admin.bj.swiyu.verifier.PostgreSQLContainerInitializer;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEventRepository;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackEventProducer;
import ch.admin.bj.swiyu.verifier.service.webhook.WebhookEventProcessor;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.QueueDispatcher;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.*;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.LogManager;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

/**
 * Collection of flows we expect a callback
 */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgreSQLContainerInitializer.class)
// Effectively disables the @Scheduled background tick of WebhookEventProcessor for this
// test class only: an interval of 1h means the initialDelay=0 tick still fires once at
// context start (harmless: DB is empty / cleaned per test), but no further tick races
// with the explicit triggerCallBackProcess() calls below.
@TestPropertySource(properties = "webhook.callback-interval=3600000")
@ExtendWith(OutputCaptureExtension.class)
class WebhookIT {
    static final String API_KEY_HEADER = "x-api-key";
    static final String API_KEY_VALUE = "1235";
    // Generous timeout for "request must arrive" assertions: avoids flakiness on slow CI
    // runners where the WebClient round-trip can easily exceed 100ms.
    private static final long REQUEST_PRESENT_TIMEOUT_MS = 2_000L;
    // Short timeout for "no request expected" assertions: the processor was already drained
    // synchronously, so a few hundred ms is enough to detect a leaked request.
    private static final long REQUEST_ABSENT_TIMEOUT_MS = 300L;

    // https://square.github.io/okhttp/#mockwebserver
    private static MockWebServer mockWebServer;
    @Autowired
    private WebhookEventProcessor webhookEventProcessor;
    @Autowired
    private CallbackEventProducer webhookEventProducer;
    @Autowired
    private CallbackEventRepository callbackEventRepository;
    @Autowired
    private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void callbackServerProperties(DynamicPropertyRegistry registry) {
        mockWebServer = new MockWebServer();
        try {
            mockWebServer.start();
            registry.add("webhook.callback-uri", () -> mockWebServer.url("/callback").toString());
            registry.add("webhook.api-key-header", () -> API_KEY_HEADER);
            registry.add("webhook.api-key-value", () -> API_KEY_VALUE);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @AfterAll
    static void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @BeforeEach
    void cleanUp() throws InterruptedException {
        // Ensures no leftover CallbackEvents from previous tests remain,
        // which would cause the PESSIMISTIC_WRITE lock in triggerProcessCallback() to block indefinitely.
        callbackEventRepository.deleteAll();

        // Reset the MockWebServer queue + drain any in-flight request that the startup
        // scheduler tick may have left behind. A fresh QueueDispatcher discards enqueued
        // but unconsumed responses from previous tests, so a test always starts with a
        // clean request/response queue.
        mockWebServer.setDispatcher(new QueueDispatcher());
        //noinspection StatementWithEmptyBody
        while (mockWebServer.takeRequest(0, TimeUnit.MILLISECONDS) != null) {
            // drain pending recorded requests
        }
    }

    @Test
    void testHighLevelCallback(CapturedOutput output) throws InterruptedException, IOException {
        // Note: This is in one single test as failing tests would influence other running tests
        // through the enqueued responses.
        mockWebServer.enqueue(new MockResponse().setResponseCode(200));
        this.webhookEventProducer.produceEvent(UUID.randomUUID());

        // When triggered the callback event should be sent and received by our mock business server
        triggerCallBackProcess(1);
        var request = mockWebServer.takeRequest(REQUEST_PRESENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        Assertions.assertThat(request).isNotNull();
        Assertions.assertThat(request.getMethod()).isEqualTo("POST");
        Assertions.assertThat(request.getHeader(API_KEY_HEADER)).isEqualTo(API_KEY_VALUE);

        // When triggered again, should not send a callback again
        // We need to enqueue a possible successful response, if we should receive a request
        mockWebServer.enqueue(new MockResponse().setResponseCode(200));
        triggerCallBackProcess(0);
        request = mockWebServer.takeRequest(REQUEST_ABSENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        Assertions.assertThat(request).isNull();
        consumeEnqueued(); // cleanup the mockWebServer

        // When multiple callbacks are there, should process all
        var num = 4;
        for (int i = 0; i < num; i++) {
            mockWebServer.enqueue(new MockResponse().setResponseCode(200));
            this.webhookEventProducer.produceEvent(UUID.randomUUID());
        }
        this.webhookEventProcessor.triggerProcessCallback();
        for (int i = 0; i < num; i++) {
            // For each there should be a call to the webhook receiver
            request = mockWebServer.takeRequest(REQUEST_PRESENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            Assertions.assertThat(request).isNotNull();
        }


        // When triggered again, should not send a callback again
        mockWebServer.enqueue(new MockResponse().setResponseCode(200));
        this.webhookEventProcessor.triggerProcessCallback();
        request = mockWebServer.takeRequest(REQUEST_ABSENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        Assertions.assertThat(request).isNull();
        consumeEnqueued(); // cleanup the mockWebServer

        // If the server has an error we want to try again until success
        mockWebServer.enqueue(new MockResponse().setResponseCode(500));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200));
        this.webhookEventProducer.produceEvent(UUID.randomUUID());
        triggerCallBackProcess(1); // We received a message, but responded with 500
        triggerCallBackProcess(1); // We received a message, now responded with 200
        // test if error is logged
        assertThat(output.getAll()).contains("500 Internal Server Error from POST http://localhost:");
    }

    /**
     * Cleanup helper, preventing the need to restart the server to clear queue
     */
    private void consumeEnqueued() throws InterruptedException {
        this.webhookEventProducer.produceEvent(UUID.randomUUID());
        triggerCallBackProcess(1);
        var request = mockWebServer.takeRequest(REQUEST_PRESENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        Assertions.assertThat(request).isNotNull();

    }

    private void triggerCallBackProcess(int numExpectedCallbacks) {
        var oldRequestCount = mockWebServer.getRequestCount();
        this.webhookEventProcessor.triggerProcessCallback();
        // MockWebServer increments its request count from the server thread, so the value
        // can lag a few ms behind the WebClient .block() return. Poll briefly to absorb
        // that lag and to detect any unexpected extra request.
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(2))
                .pollInterval(java.time.Duration.ofMillis(25))
                .untilAsserted(() -> Assertions.assertThat(mockWebServer.getRequestCount() - oldRequestCount)
                        .isEqualTo(numExpectedCallbacks));
    }

    @AfterEach
    void reset() throws Exception {
        LogManager.getLogManager().readConfiguration();
    }
}