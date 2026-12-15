package ch.admin.bj.swiyu.verifier.infrastructure.config;

import ch.admin.bj.swiyu.verifier.common.config.VerificationProperties;
import ch.admin.bj.swiyu.verifier.common.config.WebhookProperties;
import ch.admin.bj.swiyu.verifier.common.exception.ConfigurationException;
import ch.admin.bj.swiyu.verifier.infrastructure.webhook.BasicApiKeyAuthenticator;
import ch.admin.bj.swiyu.verifier.infrastructure.webhook.NoOpWebhookRequestAuthenticator;
import ch.admin.bj.swiyu.verifier.infrastructure.webhook.OAuth2ClientCredentialsAuthenticator;
import ch.admin.bj.swiyu.verifier.infrastructure.webhook.WebhookRequestAuthenticator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Configures the dedicated {@link WebClient} and the authorization strategy used for outgoing
 * webhook callbacks. The webhook authorization mode is selected with {@code webhook.auth.type}
 * (NONE, BASIC or OAUTH2).
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class WebhookClientConfiguration {

    /**
     * Name of the qualified webhook {@link WebClient} bean. It is kept separate from the default
     * {@link WebClient} because only webhook callbacks are authorized.
     */
    public static final String WEBHOOK_WEB_CLIENT = "webhookWebClient";

    /**
     * Principal name under which the webhook access token is cached. It is a fixed service principal
     * because callbacks are sent from a scheduled background job without an authenticated user.
     */
    public static final String OAUTH2_SERVICE_PRINCIPAL = "swiyu-issuer-webhook";

    private final WebhookProperties webhookProperties;
    private final VerificationProperties verificationProperties;

    @Bean(WEBHOOK_WEB_CLIENT)
    public WebClient webhookWebClient(WebClient.Builder builder) {
        return builder
                .codecs(configurer -> configurer
                        .defaultCodecs()
                        .maxInMemorySize(verificationProperties.getObjectSizeLimit()))
                .build();
    }

    @Bean
    public WebhookRequestAuthenticator webhookRequestAuthenticator(
            ObjectProvider<ClientRegistrationRepository> clientRegistrationRepository,
            ObjectProvider<OAuth2AuthorizedClientService> authorizedClientService) {
        var auth = webhookProperties.getAuth();
        log.info("Webhook callback authorization mode: {}", auth.getType());
        return switch (auth.getType()) {
            case NONE -> new NoOpWebhookRequestAuthenticator();
            case BASIC -> new BasicApiKeyAuthenticator(auth.getBasic().getHeader(), auth.getBasic().getValue());
            case OAUTH2 -> oauth2ClientCredentialsAuthenticator(
                    auth.getOauth2().getRegistrationId(), clientRegistrationRepository, authorizedClientService);
        };
    }

    private WebhookRequestAuthenticator oauth2ClientCredentialsAuthenticator(
            String registrationId,
            ObjectProvider<ClientRegistrationRepository> clientRegistrationRepository,
            ObjectProvider<OAuth2AuthorizedClientService> authorizedClientService) {
        var repository = clientRegistrationRepository.getIfAvailable();
        if (repository == null) {
            throw new ConfigurationException("webhook.auth.type is OAUTH2 but no OAuth2 client registration is configured. "
                    + "Set the spring.security.oauth2.client.registration.* and spring.security.oauth2.client.provider.* properties.");
        }
        var registration = repository.findByRegistrationId(registrationId);
        validateRegistration(registrationId, registration);

        var clientService = authorizedClientService.getIfAvailable(
                () -> new InMemoryOAuth2AuthorizedClientService(repository));
        var authorizedClientManager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(repository, clientService);
        return new OAuth2ClientCredentialsAuthenticator(
                authorizedClientManager, clientService, registrationId, OAUTH2_SERVICE_PRINCIPAL);
    }

    private static void validateRegistration(String registrationId, ClientRegistration registration) {
        if (registration == null) {
            throw new ConfigurationException("webhook.auth.type is OAUTH2 but no OAuth2 client registration with id '%s' exists. "
                    .formatted(registrationId)
                    + "Configure it with the spring.security.oauth2.client.registration.%s.* properties.".formatted(registrationId));
        }
        if (!AuthorizationGrantType.CLIENT_CREDENTIALS.equals(registration.getAuthorizationGrantType())) {
            throw new ConfigurationException("The OAuth2 client registration '%s' used for webhook auth must use the client_credentials grant type."
                    .formatted(registrationId));
        }
        if (!StringUtils.hasText(registration.getProviderDetails().getTokenUri())) {
            throw new ConfigurationException("The OAuth2 client registration '%s' used for webhook auth has no token endpoint configured."
                    .formatted(registrationId));
        }
    }
}
