package ch.admin.bj.swiyu.verifier.service.trust;

import ch.admin.bj.swiyu.tsverifier.statement.VerificationQueryPublicStatement;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;


@Getter
public class ValidatedPublicStatement extends ValidatedSingleTrustStatement{
    private VerificationQueryPublicStatement parsedStatement;

    public ValidatedPublicStatement(String trustStatement, boolean valid, long ttl, VerificationQueryPublicStatement parsedStatement) {
        super(trustStatement, valid, ttl);
        this.parsedStatement = parsedStatement;

    }
}
