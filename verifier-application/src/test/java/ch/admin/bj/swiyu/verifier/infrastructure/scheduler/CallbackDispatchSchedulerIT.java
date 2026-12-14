package ch.admin.bj.swiyu.verifier.infrastructure.scheduler;

import ch.admin.bj.swiyu.verifier.AbstractMockMvcIT;
import ch.admin.bj.swiyu.verifier.common.config.WebhookProperties;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEvent;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEventRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.TaskExecutionOutcome;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatRuntimeException;

/**
 * Integration test for {@link CallbackDispatchScheduler} against a real PostgreSQL database and a local HTTP
 * endpoint.
 *
 * <p>What is tested: how a dispatch round behaves when something goes wrong in the middle of it. Every event
 * must be marked as delivered in its own transaction, so that a failure later in the round does not cause
 * events that were already delivered to be sent again. A round must stop at the first event the endpoint
 * does not answer, and an event that another instance is delivering (row locked) must be skipped.</p>
 *
 * <p>Boundary conditions: three events with increasing timestamps; the endpoint or the database session fails
 * only once, for the second event. Rounds are triggered by the test; the scheduled interval is one hour and
 * every test waits for the run at context start, so the background job does not interfere.</p>
 *
 * <p>Expected result: the first and the third event are received exactly once and in timestamp order; only the
 * event whose delivery was interrupted may be received twice (at-least-once delivery).</p>
 */
@TestPropertySource(properties = "webhook.callback-interval=3600000")
class CallbackDispatchSchedulerIT extends AbstractMockMvcIT {

    private static final Pattern VERIFICATION_ID =
            Pattern.compile("\"verification_id\"\\s*:\\s*\"([0-9a-fA-F-]{36})\"");

    @Autowired
    private CallbackDispatchScheduler callbackDispatchScheduler;
    @Autowired
    private CallbackEventRepository callbackEventRepository;
    @Autowired
    private WebhookProperties webhookProperties;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private List<ScheduledTaskHolder> scheduledTaskHolders;

    private final List<UUID> received = new CopyOnWriteArrayList<>();
    private final Set<UUID> dropConnectionOnce = ConcurrentHashMap.newKeySet();
    private volatile Consumer<UUID> beforeResponse = id -> {
    };
    private HttpServer server;
    private String originalCallbackUri;

    @BeforeEach
    void setUp() throws IOException, InterruptedException {
        awaitStartupDispatchRound();
        callbackEventRepository.deleteAllInBatch();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/callback", this::handleCallback);
        server.start();
        originalCallbackUri = webhookProperties.getCallbackUri();
        webhookProperties.setCallbackUri("http://localhost:%d/callback".formatted(server.getAddress().getPort()));
    }

    @AfterEach
    void tearDown() {
        webhookProperties.setCallbackUri(originalCallbackUri);
        server.stop(0);
        callbackEventRepository.deleteAllInBatch();
    }

    /**
     * Reproduces the resend storm: the database session of the round is lost while the second event is being
     * sent. Events the endpoint has already accepted must not be sent again in the next round.
     */
    @Test
    void givenSessionLostWhileSendingSecondEvent_whenNextRoundRuns_thenFirstEventIsNotSentAgain() {
        var events = saveEvents(3);
        var first = events.get(0);
        var second = events.get(1);
        var third = events.get(2);
        beforeResponse = id -> {
            if (id.equals(second) && countOf(second) == 1) {
                assertThat(terminateDispatchingSession()).isEqualTo(1);
            }
        };

        assertThatRuntimeException().isThrownBy(callbackDispatchScheduler::triggerProcessCallback);
        callbackDispatchScheduler.triggerProcessCallback();

        assertThat(countOf(first)).isEqualTo(1);
        assertThat(countOf(third)).isEqualTo(1);
        // Delivery is at-least-once: only the event whose transaction was lost is sent twice
        assertThat(countOf(second)).isEqualTo(2);
        assertThat(pendingEvents()).isEmpty();
    }

    /**
     * The endpoint drops the connection for the second event. The round must stop there, so the third event is
     * not sent ahead of the second one, and the next round delivers the rest in timestamp order.
     */
    @Test
    void givenConnectionDroppedForSecondEvent_whenRoundsRun_thenRoundStopsAndEventsArriveInOrder() {
        var events = saveEvents(3);
        var first = events.get(0);
        var second = events.get(1);
        var third = events.get(2);
        dropConnectionOnce.add(second);

        callbackDispatchScheduler.triggerProcessCallback();

        assertThat(received).containsExactly(first, second);
        assertThat(pendingEvents()).containsExactly(second, third);

        callbackDispatchScheduler.triggerProcessCallback();

        assertThat(received).containsExactly(first, second, second, third);
        assertThat(pendingEvents()).isEmpty();
    }

    /**
     * An event whose row is locked by another instance (simulated by a second transaction holding the lock) is
     * skipped instead of being sent twice in parallel; the remaining events are still delivered.
     */
    @Test
    void givenEventLockedByAnotherInstance_whenRoundRuns_thenLockedEventIsSkipped() throws Exception {
        var events = saveEvents(3);
        var first = events.get(0);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var lockHolder = CompletableFuture.runAsync(() -> holdRowLock(first, locked, release));
        try {
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            callbackDispatchScheduler.triggerProcessCallback();
        } finally {
            release.countDown();
            lockHolder.get(10, TimeUnit.SECONDS);
        }

        assertThat(received).containsExactly(events.get(1), events.get(2));
        assertThat(pendingEvents()).containsExactly(first);
    }

    private void handleCallback(HttpExchange exchange) throws IOException {
        var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        var matcher = VERIFICATION_ID.matcher(body);
        if (!matcher.find()) {
            exchange.sendResponseHeaders(400, -1);
            exchange.close();
            return;
        }
        var verificationId = UUID.fromString(matcher.group(1));
        received.add(verificationId);
        if (dropConnectionOnce.remove(verificationId)) {
            // Closing the exchange before any response header is sent closes the connection
            exchange.close();
            return;
        }
        beforeResponse.accept(verificationId);
        exchange.sendResponseHeaders(200, -1);
        exchange.close();
    }

    /**
     * Waits until the run of the scheduled dispatcher at context start (initialDelay = 0) has finished. A delayed
     * startup run would otherwise see the callback URI set by {@link #setUp()} and send the events of a test
     * while the test dispatches them itself.
     */
    private void awaitStartupDispatchRound() throws InterruptedException {
        var dispatchTask = scheduledTaskHolders.stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(ScheduledTask::getTask)
                .filter(task -> task.toString().endsWith("CallbackDispatchScheduler.triggerProcessCallback"))
                .findFirst()
                .orElseThrow();
        var deadline = Instant.now().plusSeconds(10);
        while (!Set.of(TaskExecutionOutcome.Status.SUCCESS, TaskExecutionOutcome.Status.ERROR)
                .contains(dispatchTask.getLastExecutionOutcome().status())) {
            assertThat(Instant.now()).as("end of the dispatch round at context start").isBefore(deadline);
            Thread.sleep(25);
        }
    }

    private List<UUID> saveEvents(int count) {
        var start = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var events = new ArrayList<CallbackEvent>();
        for (int i = 0; i < count; i++) {
            events.add(CallbackEvent.builder()
                    .verificationId(UUID.randomUUID())
                    .timestamp(start.plusSeconds(i))
                    .build());
        }
        callbackEventRepository.saveAll(events);
        return events.stream().map(CallbackEvent::getVerificationId).toList();
    }

    private List<UUID> pendingEvents() {
        return jdbcTemplate.queryForList("SELECT verification_id FROM callback_event ORDER BY timestamp", UUID.class);
    }

    private long countOf(UUID verificationId) {
        return received.stream().filter(verificationId::equals).count();
    }

    /**
     * Ends the database session that is waiting for the HTTP response, like PostgreSQL does when the
     * idle-in-transaction timeout expires or the connection is lost.
     */
    private int terminateDispatchingSession() {
        return jdbcTemplate.queryForList("""
                SELECT pg_terminate_backend(pid) FROM pg_stat_activity
                WHERE pid <> pg_backend_pid()
                  AND state = 'idle in transaction'
                  AND query ILIKE '%callback_event%'
                """, Boolean.class).size();
    }

    private void holdRowLock(UUID verificationId, CountDownLatch locked, CountDownLatch release) {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.executeWithoutResult(status -> {
            jdbcTemplate.queryForList("SELECT id FROM callback_event WHERE verification_id = ? FOR UPDATE",
                    verificationId);
            locked.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
