package ch.admin.bj.swiyu.verifier.service.vqps;

import ch.admin.bj.swiyu.verifier.common.config.TrustRegistryProperties;
import ch.admin.bj.swiyu.verifier.domain.ecosystem.EcosystemApiType;
import ch.admin.bj.swiyu.verifier.domain.ecosystem.TokenApi;
import ch.admin.bj.swiyu.verifier.domain.ecosystem.TokenSet;
import ch.admin.bj.swiyu.verifier.domain.ecosystem.TokenSetRepository;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockAssert;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link VqpsTokenService}.
 *
 * <p>Covers: token acquisition strategy (DB refresh-token → bootstrap → client_credentials),
 * {@link VqpsTokenService#getAccessToken()} DB lookup, and the forced refresh after a rejected
 * token, including concurrent callers that compete for the refresh lock.</p>
 *
 * <p>{@link LockAssert.TestHelper#makeAllAssertsPass(boolean)} is used to bypass the
 * distributed lock assertion in tests, together with an in-memory {@link LockProvider} that
 * grants the lock to one caller at a time to enable real execution via
 * {@link DefaultLockingTaskExecutor}.</p>
 */
class VqpsTokenServiceTest {

    private static final String ACCESS_TOKEN = "access-token-value";
    private static final String REFRESH_TOKEN_DB = "refresh-token-from-db";
    private static final String BOOTSTRAP_TOKEN = "bootstrap-refresh-token";
    private static final String CLIENT_ID = "test-client";
    private static final String CLIENT_SECRET = "test-secret";

    private static final String REJECTED_ACCESS_TOKEN = "rejected-access-token";
    private static final String NEW_ACCESS_TOKEN = "new-access-token";
    private static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(2);

    private TrustRegistryProperties properties;
    private TokenSetRepository tokenSetRepository;
    private TokenApi tokenApi;
    private InMemoryLockProvider lockProvider;
    private VqpsTokenService service;

    @BeforeEach
    void setUp() {
        // Let LockAssert.assertLocked() always pass in tests
        LockAssert.TestHelper.makeAllAssertsPass(true);

        properties = mock(TrustRegistryProperties.class);
        tokenSetRepository = mock(TokenSetRepository.class);
        tokenApi = mock(TokenApi.class);

        when(properties.getOauthClientId()).thenReturn(CLIENT_ID);
        when(properties.getOauthClientSecret()).thenReturn(CLIENT_SECRET);
        when(properties.getTokenRefreshWaitTimeout()).thenReturn(Duration.ofSeconds(30));
        when(properties.getTokenRefreshLockAtMostFor()).thenReturn(LOCK_AT_MOST_FOR);

        lockProvider = new InMemoryLockProvider();

        service = new VqpsTokenService(
                properties,
                tokenSetRepository,
                new DefaultLockingTaskExecutor(lockProvider),
                tokenApi
        );
    }

    @AfterEach
    void tearDown() {
        LockAssert.TestHelper.makeAllAssertsPass(false);
    }

    // -------------------------------------------------------------------------
    // getAccessToken
    // -------------------------------------------------------------------------

    @Test
    void getAccessToken_whenTokenInDb_returnsAccessToken() {
        TokenSet tokenSet = tokenSetWithAccessToken(ACCESS_TOKEN);
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenReturn(Optional.of(tokenSet));

        assertThat(service.getAccessToken()).isEqualTo(ACCESS_TOKEN);
    }

    @Test
    void getAccessToken_whenNoTokenInDb_throwsIllegalStateException() {
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenReturn(Optional.empty());

        assertThatThrownBy(service::getAccessToken)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No token found");
    }

    // -------------------------------------------------------------------------
    // requestNewTokenSet – Scenario 1: DB refresh token available
    // -------------------------------------------------------------------------

    @Test
    void requestNewTokenSet_withDbRefreshToken_usesRefreshTokenGrant() {
        TokenSet existing = tokenSetWithRefreshToken(REFRESH_TOKEN_DB);
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenReturn(Optional.of(existing));
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN_DB, "refresh_token"))
                .thenReturn(new TokenApi.TokenResponse(ACCESS_TOKEN, "new-refresh-token"));
        when(tokenSetRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.requestNewTokenSet();

        verify(tokenApi).getNewToken(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN_DB, "refresh_token");
    }

    // -------------------------------------------------------------------------
    // requestNewTokenSet – Scenario 2: DB refresh fails, bootstrap token used
    // -------------------------------------------------------------------------

    @Test
    void requestNewTokenSet_whenDbRefreshFails_usesBootstrapToken() {
        when(properties.getBootstrapRefreshToken()).thenReturn(BOOTSTRAP_TOKEN);
        TokenSet existing = tokenSetWithRefreshToken(REFRESH_TOKEN_DB);
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenReturn(Optional.of(existing));

        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN_DB, "refresh_token"))
                .thenThrow(new RuntimeException("DB token invalid"));
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, BOOTSTRAP_TOKEN, "refresh_token"))
                .thenReturn(new TokenApi.TokenResponse(ACCESS_TOKEN, "bootstrap-new-refresh"));
        when(tokenSetRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.requestNewTokenSet();

        verify(tokenApi).getNewToken(CLIENT_ID, CLIENT_SECRET, BOOTSTRAP_TOKEN, "refresh_token");
    }

    // -------------------------------------------------------------------------
    // requestNewTokenSet – Scenario 3: no DB token → bootstrap token used
    // -------------------------------------------------------------------------

    @Test
    void requestNewTokenSet_withNoDbToken_usesBootstrapToken() {
        when(properties.getBootstrapRefreshToken()).thenReturn(BOOTSTRAP_TOKEN);
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenReturn(Optional.empty());
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, BOOTSTRAP_TOKEN, "refresh_token"))
                .thenReturn(new TokenApi.TokenResponse(ACCESS_TOKEN, "new-refresh-token"));
        when(tokenSetRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.requestNewTokenSet();

        verify(tokenApi).getNewToken(CLIENT_ID, CLIENT_SECRET, BOOTSTRAP_TOKEN, "refresh_token");
    }

    // -------------------------------------------------------------------------
    // requestNewTokenSet – Scenario 4: no DB, no bootstrap → exception
    // -------------------------------------------------------------------------

    @Test
    void requestNewTokenSet_withNoDbTokenAndNoBootstrap_throwsIllegalStateException() {
        when(properties.getBootstrapRefreshToken()).thenReturn(null);
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenReturn(Optional.empty());

        assertThatThrownBy(service::requestNewTokenSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bootstrap-refresh-token");
    }

    // -------------------------------------------------------------------------
    // requestNewTokenSet – persists the new token set
    // -------------------------------------------------------------------------

    @Test
    void requestNewTokenSet_persistsNewTokenSetToDb() {
        when(properties.getBootstrapRefreshToken()).thenReturn(BOOTSTRAP_TOKEN);
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenReturn(Optional.empty());
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, BOOTSTRAP_TOKEN, "refresh_token"))
                .thenReturn(new TokenApi.TokenResponse(ACCESS_TOKEN, "new-rt"));
        when(tokenSetRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        TokenSet result = service.requestNewTokenSet();

        verify(tokenSetRepository).save(any(TokenSet.class));
        assertThat(result.getAccessToken()).isEqualTo(ACCESS_TOKEN);
    }

    // -------------------------------------------------------------------------
    // forceRefreshAccessToken
    // -------------------------------------------------------------------------

    @Test
    void forceRefreshAccessToken_lockFree_refreshesAndReturnsNewToken() {
        var stored = storedTokenSet(REJECTED_ACCESS_TOKEN, REFRESH_TOKEN_DB);
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN_DB, "refresh_token"))
                .thenReturn(new TokenApi.TokenResponse(NEW_ACCESS_TOKEN, "rotated-refresh-token"));

        assertThat(service.forceRefreshAccessToken(REJECTED_ACCESS_TOKEN)).isEqualTo(NEW_ACCESS_TOKEN);
        assertThat(stored.get().access_token()).isEqualTo(NEW_ACCESS_TOKEN);
        assertThat(stored.get().refresh_token()).isEqualTo("rotated-refresh-token");
    }

    /**
     * Another instance has already replaced the rejected token: the stored token is reused and no further
     * refresh (which would rotate the refresh token again) is made.
     */
    @Test
    void forceRefreshAccessToken_tokenAlreadyReplaced_returnsStoredTokenWithoutRefreshing() {
        storedTokenSet(NEW_ACCESS_TOKEN, REFRESH_TOKEN_DB);

        assertThat(service.forceRefreshAccessToken(REJECTED_ACCESS_TOKEN)).isEqualTo(NEW_ACCESS_TOKEN);
        verifyNoInteractions(tokenApi);
        assertThat(lockProvider.configurations).isEmpty();
    }

    /**
     * Two callers (instances or threads) get a 401 with the same token at the same time. Only one of them may
     * refresh the token; the other one must wait for the new token instead of failing.
     */
    @Test
    void forceRefreshAccessToken_concurrentCallers_allReceiveTheNewTokenFromOneRefresh() throws Exception {
        storedTokenSet(REJECTED_ACCESS_TOKEN, REFRESH_TOKEN_DB);
        var bothTriedToLock = new CountDownLatch(2);
        lockProvider.onLockAttempt = bothTriedToLock::countDown;
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN_DB, "refresh_token")).thenAnswer(inv -> {
            // Answer only once the other caller has tried to get the lock as well
            bothTriedToLock.await(5, TimeUnit.SECONDS);
            return new TokenApi.TokenResponse(NEW_ACCESS_TOKEN, "rotated-refresh-token");
        });

        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> service.forceRefreshAccessToken(REJECTED_ACCESS_TOKEN));
            var second = executor.submit(() -> service.forceRefreshAccessToken(REJECTED_ACCESS_TOKEN));

            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(NEW_ACCESS_TOKEN);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(NEW_ACCESS_TOKEN);
        } finally {
            executor.shutdownNow();
        }
        verify(tokenApi, times(1)).getNewToken(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void forceRefreshAccessToken_lockHeldElsewhereAndNoNewToken_throwsAfterWaitTimeout() {
        storedTokenSet(REJECTED_ACCESS_TOKEN, REFRESH_TOKEN_DB);
        when(properties.getTokenRefreshWaitTimeout()).thenReturn(Duration.ofMillis(700));
        lockProvider.held.set(true);

        var start = System.nanoTime();
        assertThatThrownBy(() -> service.forceRefreshAccessToken(REJECTED_ACCESS_TOKEN))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No new vqPS access token");

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(700));
        verifyNoInteractions(tokenApi);
    }

    @Test
    void forceRefreshAccessToken_refreshFails_throwsIllegalStateException() {
        storedTokenSet(REJECTED_ACCESS_TOKEN, null);
        when(properties.getBootstrapRefreshToken()).thenReturn(null);

        assertThatThrownBy(() -> service.forceRefreshAccessToken(REJECTED_ACCESS_TOKEN))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("forceRefreshAccessToken failed");
        assertThat(lockProvider.held).isFalse();
    }

    /**
     * ShedLock computes the lock deadline from the creation time of the configuration, so every lock attempt
     * must use a new one with the configured maximum lock time.
     */
    @Test
    void forceRefreshAccessToken_lockConfiguration_isCreatedForTheAttemptWithConfiguredLockAtMostFor() {
        storedTokenSet(REJECTED_ACCESS_TOKEN, REFRESH_TOKEN_DB);
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN_DB, "refresh_token"))
                .thenReturn(new TokenApi.TokenResponse(NEW_ACCESS_TOKEN, "rotated-refresh-token"));
        var beforeCall = Instant.now();

        service.forceRefreshAccessToken(REJECTED_ACCESS_TOKEN);

        assertThat(lockProvider.configurations).singleElement().satisfies(configuration -> {
            assertThat(configuration.getName()).isEqualTo(VqpsTokenService.REFRESH_LOCK_NAME);
            assertThat(configuration.getLockAtMostFor()).isEqualTo(LOCK_AT_MOST_FOR);
            assertThat(configuration.getLockAtMostUntil()).isAfterOrEqualTo(beforeCall.plus(LOCK_AT_MOST_FOR));
        });
    }

    // -------------------------------------------------------------------------
    // refreshTokenSetWithLock
    // -------------------------------------------------------------------------

    @Test
    void refreshTokenSetWithLock_lockFree_refreshesTokenSet() {
        var stored = storedTokenSet(ACCESS_TOKEN, REFRESH_TOKEN_DB);
        when(tokenApi.getNewToken(CLIENT_ID, CLIENT_SECRET, REFRESH_TOKEN_DB, "refresh_token"))
                .thenReturn(new TokenApi.TokenResponse(NEW_ACCESS_TOKEN, "rotated-refresh-token"));

        service.refreshTokenSetWithLock();

        assertThat(stored.get().access_token()).isEqualTo(NEW_ACCESS_TOKEN);
        assertThat(lockProvider.held).isFalse();
    }

    @Test
    void refreshTokenSetWithLock_lockHeldElsewhere_skipsRefresh() {
        lockProvider.held.set(true);

        service.refreshTokenSetWithLock();

        verifyNoInteractions(tokenApi, tokenSetRepository);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /**
     * Backs the repository mock with a single stored token set. Every read returns a new entity, like a
     * database read in its own transaction does, and every save replaces the stored state.
     */
    private AtomicReference<TokenApi.TokenResponse> storedTokenSet(String accessToken, String refreshToken) {
        var stored = new AtomicReference<>(new TokenApi.TokenResponse(accessToken, refreshToken));
        when(tokenSetRepository.findById(EcosystemApiType.TRUST_STATEMENTS_AUTHORING)).thenAnswer(inv -> {
            var tokenSet = new TokenSet();
            tokenSet.apply(EcosystemApiType.TRUST_STATEMENTS_AUTHORING, stored.get());
            return Optional.of(tokenSet);
        });
        when(tokenSetRepository.save(any())).thenAnswer(inv -> {
            TokenSet tokenSet = inv.getArgument(0);
            stored.set(new TokenApi.TokenResponse(tokenSet.getAccessToken(), tokenSet.getRefreshToken()));
            return tokenSet;
        });
        return stored;
    }

    /**
     * Lock provider that grants the lock to one caller at a time, like the shared database lock does across
     * instances, and records the configuration of every lock attempt.
     */
    private static final class InMemoryLockProvider implements LockProvider {
        private final AtomicBoolean held = new AtomicBoolean();
        private final List<LockConfiguration> configurations = new CopyOnWriteArrayList<>();
        private volatile Runnable onLockAttempt = () -> {
        };

        @Override
        public Optional<SimpleLock> lock(LockConfiguration lockConfiguration) {
            configurations.add(lockConfiguration);
            onLockAttempt.run();
            if (held.compareAndSet(false, true)) {
                return Optional.of(() -> held.set(false));
            }
            return Optional.empty();
        }
    }

    private static TokenSet tokenSetWithAccessToken(String accessToken) {
        TokenSet ts = new TokenSet();
        ts.apply(EcosystemApiType.TRUST_STATEMENTS_AUTHORING, new TokenApi.TokenResponse(accessToken, null));
        return ts;
    }

    private static TokenSet tokenSetWithRefreshToken(String refreshToken) {
        TokenSet ts = new TokenSet();
        ts.apply(EcosystemApiType.TRUST_STATEMENTS_AUTHORING, new TokenApi.TokenResponse(ACCESS_TOKEN, refreshToken));
        return ts;
    }
}
