package ch.admin.bj.swiyu.verifier.infrastructure.webhook;

import ch.admin.bj.swiyu.verifier.service.webhook.WebhookAuthenticationException;
import ch.admin.bj.swiyu.verifier.service.webhook.WebhookRequestAuthenticator;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;

/**
 * Applies an OAuth2 {@code client_credentials} access token as {@code Authorization: Bearer ...}
 * to outgoing webhook callbacks ({@code webhook.auth.type=OAUTH2}).
 * <p>
 * The token is obtained and cached by the {@link OAuth2AuthorizedClientManager}. The manager used
 * here ({@code AuthorizedClientServiceOAuth2AuthorizedClientManager}) does not depend on an HTTP
 * request context and is therefore safe to use from the scheduler thread of the webhook processor.
 */
public final class OAuth2ClientCredentialsAuthenticator implements WebhookRequestAuthenticator {

    private final OAuth2AuthorizedClientManager authorizedClientManager;
    private final OAuth2AuthorizedClientService authorizedClientService;
    private final String registrationId;
    private final String principalName;

    public OAuth2ClientCredentialsAuthenticator(OAuth2AuthorizedClientManager authorizedClientManager,
                                                OAuth2AuthorizedClientService authorizedClientService,
                                                String registrationId,
                                                String principalName) {
        this.authorizedClientManager = authorizedClientManager;
        this.authorizedClientService = authorizedClientService;
        this.registrationId = registrationId;
        this.principalName = principalName;
    }

    @Override
    public WebClient.RequestHeadersSpec<?> authenticate(WebClient.RequestHeadersSpec<?> request) {
        var authorizedClient = authorize();
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + authorizedClient.getAccessToken().getTokenValue());
    }

    @Override
    public void onUnauthorized() {
        // Discard the cached token so that the retry obtains a fresh one.
        authorizedClientService.removeAuthorizedClient(registrationId, principalName);
    }

    private OAuth2AuthorizedClient authorize() {
        var principal = new UsernamePasswordAuthenticationToken(principalName, null, List.of());
        try {
            var authorizedClient = authorizedClientManager.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId(registrationId)
                    .principal(principal)
                    .build());
            if (authorizedClient == null) {
                throw new WebhookAuthenticationException(
                        "No authorized client available for webhook OAuth2 registration '%s'".formatted(registrationId));
            }
            return authorizedClient;
        } catch (OAuth2AuthorizationException e) {
            throw new WebhookAuthenticationException(
                    "Failed to obtain an OAuth2 access token for webhook registration '%s'".formatted(registrationId), e);
        }
    }
}
