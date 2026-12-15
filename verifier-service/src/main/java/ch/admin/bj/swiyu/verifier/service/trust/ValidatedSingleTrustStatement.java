package ch.admin.bj.swiyu.verifier.service.trust;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import org.jspecify.annotations.NonNull;

import java.util.Optional;

@Getter
@AllArgsConstructor
public class ValidatedSingleTrustStatement {
    private String trustStatement;
    private boolean valid;
    private long ttl;

    public Optional<String> getTrustStatement() {
        return Optional.ofNullable(trustStatement);
    }
}
