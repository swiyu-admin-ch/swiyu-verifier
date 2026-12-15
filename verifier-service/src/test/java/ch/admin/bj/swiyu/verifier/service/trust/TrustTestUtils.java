package ch.admin.bj.swiyu.verifier.service.trust;

import ch.admin.bj.swiyu.tsverifier.statement.VerificationQueryPublicStatement;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public class TrustTestUtils {
    public static VerificationQueryPublicStatement createVQPS(String sub, UUID jti, Instant expiry, String requestScope, Map<String, Object> dcqlQuery) {
        var vqPS = new VerificationQueryPublicStatement();
        vqPS.setSub(sub);
        vqPS.setJti(jti);
        vqPS.setExp(expiry);
        var vqPSRequest = new VerificationQueryPublicStatement.VerificationRequestObject();
        vqPSRequest.setScope(requestScope);
        vqPSRequest.setQuery(dcqlQuery);
        vqPSRequest.setType("DCQL");
        vqPS.setRequest(vqPSRequest);
        return vqPS;
    }
}
