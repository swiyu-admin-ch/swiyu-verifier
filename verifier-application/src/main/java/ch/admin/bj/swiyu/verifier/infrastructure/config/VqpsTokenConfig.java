package ch.admin.bj.swiyu.verifier.infrastructure.config;

import ch.admin.bj.swiyu.verifier.common.config.TrustRegistryProperties;
import ch.admin.bj.swiyu.verifier.domain.ecosystem.TokenApi;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.support.WebClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Spring configuration for the vqPS OAuth2 token infrastructure.
 *
 * <p>Intentionally separated from {@link VqpsB2BApiConfig} to break the circular
 * dependency that would arise if the {@link TokenApi} bean were defined in the same class
 * that also depends on {@link ch.admin.bj.swiyu.verifier.service.vqps.VqpsTokenService}.</p>
 *
 * <p>Only active when {@code swiyu.trust-registry.tms-authoring-url} is configured.</p>
 */
@Configuration
@RequiredArgsConstructor
@ConditionalOnExpression("'${swiyu.trust-registry.tms-authoring-url:}'.length() > 0 and '${swiyu.trust-registry.oauth-token-url:}'.length() > 0")
public class VqpsTokenConfig {

    private final TrustRegistryProperties properties;
    private final WebClient webClient;

    /**
     * Creates a {@link TokenApi} HTTP proxy pointed at the configured OAuth2 token endpoint.
     * Used by {@link ch.admin.bj.swiyu.verifier.service.vqps.VqpsTokenService} to fetch
     * and refresh tokens without manual {@code WebClient} form-post boilerplate.
     *
     * @return the {@link TokenApi} HTTP service proxy
     */
    @Bean
    public TokenApi vqpsTokenApi() {
        var tokenWebClient = webClient.mutate()
                .baseUrl(properties.getOauthTokenUrl().toExternalForm())
                .build();
        return HttpServiceProxyFactory
                .builderFor(WebClientAdapter.create(tokenWebClient))
                .build()
                .createClient(TokenApi.class);
    }
}


