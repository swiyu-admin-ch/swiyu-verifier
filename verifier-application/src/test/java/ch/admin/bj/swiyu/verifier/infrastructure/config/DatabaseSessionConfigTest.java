package ch.admin.bj.swiyu.verifier.infrastructure.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class DatabaseSessionConfigTest {

    @Test
    void parseTimeout_notConfigured_returnsDefaultOf120Seconds() {
        assertThat(DatabaseSessionConfig.parseTimeout(null)).isEqualTo(Duration.ofSeconds(120));
        assertThat(DatabaseSessionConfig.parseTimeout(" ")).isEqualTo(Duration.ofSeconds(120));
    }

    @Test
    void parseTimeout_supportedFormats_returnsDuration() {
        assertThat(DatabaseSessionConfig.parseTimeout("90s")).isEqualTo(Duration.ofSeconds(90));
        assertThat(DatabaseSessionConfig.parseTimeout("5m")).isEqualTo(Duration.ofMinutes(5));
        assertThat(DatabaseSessionConfig.parseTimeout("PT2M")).isEqualTo(Duration.ofMinutes(2));
        assertThat(DatabaseSessionConfig.parseTimeout("1500ms")).isEqualTo(Duration.ofMillis(1500));
    }

    @Test
    void parseTimeout_plainNumber_isReadAsSeconds() {
        assertThat(DatabaseSessionConfig.parseTimeout("300")).isEqualTo(Duration.ofSeconds(300));
    }

    @Test
    void parseTimeout_zero_disablesTimeout() {
        assertThat(DatabaseSessionConfig.parseTimeout("0")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1s", "abc", "120s; DROP TABLE management", "'120s'", "30d", "500us"})
    void parseTimeout_invalidValue_throwsIllegalArgumentException(String value) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> DatabaseSessionConfig.parseTimeout(value))
                .withMessageContaining(DatabaseSessionConfig.IDLE_IN_TRANSACTION_TIMEOUT_PROPERTY);
    }

    @Test
    void withIdleInTransactionTimeout_noInitSql_returnsSetStatementInMilliseconds() {
        assertThat(DatabaseSessionConfig.withIdleInTransactionTimeout(null, Duration.ofSeconds(120)))
                .isEqualTo("SET idle_in_transaction_session_timeout = 120000");
    }

    @Test
    void withIdleInTransactionTimeout_operatorInitSql_keepsItAfterTheTimeoutStatement() {
        var initSql = DatabaseSessionConfig.withIdleInTransactionTimeout(
                "SET search_path TO verifier", Duration.ofMinutes(1));

        assertThat(initSql).isEqualTo("SET idle_in_transaction_session_timeout = 60000; SET search_path TO verifier");
    }

    @Test
    void withIdleInTransactionTimeout_disabled_keepsInitSqlUnchanged() {
        assertThat(DatabaseSessionConfig.withIdleInTransactionTimeout("SELECT 1", Duration.ZERO)).isEqualTo("SELECT 1");
        assertThat(DatabaseSessionConfig.withIdleInTransactionTimeout(null, Duration.ZERO)).isNull();
    }

    @Test
    void idleInTransactionTimeoutPostProcessor_hikariDataSource_addsTimeoutToInitSql() {
        var environment = new MockEnvironment()
                .withProperty(DatabaseSessionConfig.IDLE_IN_TRANSACTION_TIMEOUT_PROPERTY, "45s");
        var postProcessor = DatabaseSessionConfig.idleInTransactionTimeoutPostProcessor(environment);
        try (var dataSource = new HikariDataSource()) {
            dataSource.setConnectionInitSql("SET application_name = 'verifier'");

            var result = postProcessor.postProcessAfterInitialization(dataSource, "dataSource");

            assertThat(result).isSameAs(dataSource);
            assertThat(dataSource.getConnectionInitSql())
                    .isEqualTo("SET idle_in_transaction_session_timeout = 45000; SET application_name = 'verifier'");
        }
    }

    @Test
    void idleInTransactionTimeoutPostProcessor_otherBean_returnsBeanUnchanged() {
        var postProcessor = DatabaseSessionConfig.idleInTransactionTimeoutPostProcessor(new MockEnvironment());
        var bean = new Object();

        assertThat(postProcessor.postProcessAfterInitialization(bean, "other")).isSameAs(bean);
    }
}
