package ch.admin.bj.swiyu.verifier.service.trust;

import ch.admin.bj.swiyu.tsverifier.statement.VerificationQueryPublicStatement;
import lombok.Getter;

import java.util.Optional;


@Getter
public class ValidatedPublicStatement extends ValidatedSingleTrustStatement{
    private final VerificationQueryPublicStatement parsedStatement;

    /**
     * Constructor for an invalid Public Statement.
     */
    public ValidatedPublicStatement() {
        super(null, false, 0);
        this.parsedStatement = null;
    }

    public ValidatedPublicStatement(String trustStatement, boolean valid, long ttl, VerificationQueryPublicStatement parsedStatement) {
        super(trustStatement, valid, ttl);
        this.parsedStatement = parsedStatement;
    }

    public Optional<VerificationQueryPublicStatement> getParsedStatement() {
        return Optional.ofNullable(parsedStatement);
    }
}
