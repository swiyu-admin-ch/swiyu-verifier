package ch.admin.bj.swiyu.verifier.infrastructure.config;

import ch.admin.bj.swiyu.verifier.AbstractMockMvcIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration test for {@link DatabaseSessionConfig} against a real PostgreSQL database.
 *
 * <p>What is tested: the configured idle-in-transaction timeout is applied to the pooled connections, and an init
 * SQL provided by the operator through {@code spring.datasource.hikari.connection-init-sql} still runs.</p>
 *
 * <p>Boundary conditions: the timeout is configured as {@code 45s} and the operator init SQL sets the
 * {@code application_name} of the session.</p>
 *
 * <p>Expected result: a connection from the pool reports {@code idle_in_transaction_session_timeout = 45s} and the
 * {@code application_name} set by the operator init SQL.</p>
 */
@TestPropertySource(properties = {
        "database.idle-in-transaction-timeout=45s",
        "spring.datasource.hikari.connection-init-sql=SET application_name = 'operator-init-sql'"
})
class DatabaseSessionConfigIT extends AbstractMockMvcIT {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void givenTimeoutAndOperatorInitSql_whenConnectionIsUsed_thenBothAreApplied() {
        assertThat(jdbcTemplate.queryForObject("SHOW idle_in_transaction_session_timeout", String.class))
                .isEqualTo("45s");
        assertThat(jdbcTemplate.queryForObject("SHOW application_name", String.class))
                .isEqualTo("operator-init-sql");
    }
}
