package ch.admin.bj.swiyu.verifier.infrastructure.config;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.env.Environment;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/**
 * Applies PostgreSQL's {@code idle_in_transaction_session_timeout} to every pooled database connection.
 *
 * <p>Without it, a transaction of an instance that stops making progress (paused container, hung thread, network
 * partition) keeps its row locks until the connection is closed, which can block the other instances. With the
 * timeout, PostgreSQL ends a session that has been idle inside a transaction for longer than the configured
 * duration and releases its locks.</p>
 *
 * <p>The timeout is set with {@code database.idle-in-transaction-timeout} (env {@code DB_IDLE_IN_TRANSACTION_TIMEOUT},
 * default 120 seconds, plain numbers are seconds, {@code 0} disables it). It must be longer than the longest pause
 * between two statements of a transaction. The {@code SET} statement is put in front of
 * {@code spring.datasource.hikari.connection-init-sql}, so an init SQL configured by the operator still runs, after
 * it, and can override the value.</p>
 */
@Configuration(proxyBeanMethods = false)
public class DatabaseSessionConfig {

    static final String IDLE_IN_TRANSACTION_TIMEOUT_PROPERTY = "database.idle-in-transaction-timeout";
    static final Duration DEFAULT_IDLE_IN_TRANSACTION_TIMEOUT = Duration.ofSeconds(120);

    /**
     * Registers the post processor that adds the timeout to the connection init SQL of the Hikari pool.
     *
     * @param environment the environment to read the timeout from
     * @return the post processor
     */
    @Bean
    static BeanPostProcessor idleInTransactionTimeoutPostProcessor(Environment environment) {
        var timeout = parseTimeout(environment.getProperty(IDLE_IN_TRANSACTION_TIMEOUT_PROPERTY));
        return new IdleInTransactionTimeoutPostProcessor(timeout);
    }

    /**
     * Parses the configured timeout. Accepts the usual Spring Boot duration formats ({@code 120s}, {@code 2m},
     * {@code PT2M}); a plain number is read as seconds.
     *
     * @param value the configured value, may be {@code null} or blank for the default
     * @return the timeout, {@link Duration#ZERO} if disabled
     * @throws IllegalArgumentException if the value is not a duration or out of the range PostgreSQL accepts
     */
    static Duration parseTimeout(String value) {
        if (StringUtils.isBlank(value)) {
            return DEFAULT_IDLE_IN_TRANSACTION_TIMEOUT;
        }
        Duration timeout;
        try {
            timeout = DurationStyle.detectAndParse(value.trim(), ChronoUnit.SECONDS);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid %s '%s', expected a duration such as 120s"
                    .formatted(IDLE_IN_TRANSACTION_TIMEOUT_PROPERTY, value), e);
        }
        if (timeout.isNegative() || timeout.toMillis() > Integer.MAX_VALUE
                || (!timeout.isZero() && timeout.toMillis() == 0)) {
            throw new IllegalArgumentException(
                    "Invalid %s '%s', must be 0 (disabled) or between 1ms and %dms".formatted(
                            IDLE_IN_TRANSACTION_TIMEOUT_PROPERTY, value, Integer.MAX_VALUE));
        }
        return timeout;
    }

    /**
     * Returns the connection init SQL with the timeout statement in front of the given init SQL.
     *
     * @param initSql the init SQL configured so far, may be {@code null}
     * @param timeout the timeout to apply; {@link Duration#ZERO} leaves the init SQL unchanged
     * @return the combined init SQL
     */
    static String withIdleInTransactionTimeout(String initSql, Duration timeout) {
        if (timeout.isZero()) {
            return initSql;
        }
        // Formatted from a validated Duration as integer milliseconds, so no configured text ends up in the SQL
        var statement = "SET idle_in_transaction_session_timeout = " + timeout.toMillis();
        return StringUtils.isBlank(initSql) ? statement : statement + "; " + initSql;
    }

    /**
     * Adds the timeout to the connection init SQL of every {@link HikariDataSource} once its configuration has been
     * bound and before the pool opens its first connection.
     */
    static final class IdleInTransactionTimeoutPostProcessor implements BeanPostProcessor, PriorityOrdered {

        private final Duration timeout;

        IdleInTransactionTimeoutPostProcessor(Duration timeout) {
            this.timeout = timeout;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof HikariDataSource dataSource) {
                var initSql = withIdleInTransactionTimeout(dataSource.getConnectionInitSql(), timeout);
                dataSource.setConnectionInitSql(initSql);
            }
            return bean;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }
}
