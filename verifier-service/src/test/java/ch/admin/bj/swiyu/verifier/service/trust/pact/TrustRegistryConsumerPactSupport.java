package ch.admin.bj.swiyu.verifier.service.trust.pact;

import au.com.dius.pact.consumer.MockServer;
import ch.admin.bj.swiyu.core.trust.client.api.Statements20Api;
import ch.admin.bj.swiyu.core.trust.client.invoker.ApiClient;
import ch.admin.bj.swiyu.tsverifier.statement.StatementParser;
import ch.admin.bj.swiyu.verifier.common.config.CacheProperties;
import ch.admin.bj.swiyu.verifier.common.config.TrustRegistryProperties;
import ch.admin.bj.swiyu.verifier.service.trust.CacheMaintenanceService;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementCacheService;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementValidator;
import ch.admin.bj.swiyu.verifier.service.trust.TrustStatementValidator.TrustStatementValidationResult;

import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class TrustRegistryConsumerPactSupport {

    static final String CONSUMER = "swiyu-verifier";
    static final String PROVIDER = "swiyu-trust-registry";

    static final String ISSUER_DID =
            "did:webvh:QmYyQSo1c1Ym7orWxLYvCrzRLZad5ZxQ8HkBLyEE4RRBB1:identifier.admin.ch:api:v1:did";
    static final String VERIFIER_DID =
            "did:webvh:QmWmyoMoctfbAaiEs5r9gf3vQfvT9mZQh1kStKa8BRcMT5:identifier.admin.ch:api:v1:did";
    static final String NON_COMPLIANT_ACTOR_DID = "did:example:non-compliant-actor";

    static final String VCT_ELFA = "https://example.ch/vct/elfa";
    static final String VCT_MDL = "https://example.ch/vct/mdl";
    static final String PROTECTED_FIELD_FIRST_NAME = "first_name";
    static final String PROTECTED_FIELD_PERSONAL_ADMINISTRATIVE_NUMBER = "personal_administrative_number";

    static final String COMPACT_JWT_REGEX =
            "^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$";

    private TrustRegistryConsumerPactSupport() {
    }

    static Statements20Api buildApi(final MockServer mockServer) {
        final ApiClient apiClient = new ApiClient();
        apiClient.setBasePath(mockServer.getUrl());
        return new Statements20Api(apiClient);
    }

    static TrustStatementCacheService buildCacheService(final MockServer mockServer) {
        final TrustRegistryProperties properties = new TrustRegistryProperties();
        properties.setMaxCacheSize(100);
        properties.setClockSkewBufferSeconds(0);
        properties.setMaxCacheTtlSeconds(0);

        final TrustStatementValidator trustStatementValidator = mock(TrustStatementValidator.class);
        when(trustStatementValidator.trustStatementValidityWindow(any()))
                .thenReturn(new TrustStatementValidationResult(true, TimeUnit.MINUTES.toNanos(5)));

        return new TrustStatementCacheService(
                buildApi(mockServer),
                properties,
                mock(CacheMaintenanceService.class),
                trustStatementValidator,
                new CacheProperties(),
                new StatementParser());
    }
}
