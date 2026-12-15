package ch.admin.bj.swiyu.verifier.infrastructure.webhook;

import org.springframework.web.reactive.function.client.WebClient;

/**
 * Applies the configured authorization to outgoing webhook callback requests.
 * <p>
 * Implementations are provided by the application module and selected based on
 * {@code webhook.auth.type} (NONE, BASIC or OAUTH2).
 */
@FunctionalInterface
public interface WebhookRequestAuthenticator {

    /**
     * Applies authorization to the given request.
     *
     * @param request the outgoing webhook request
     * @return the request to be sent, with authorization applied
     * @throws WebhookAuthenticationException if the credentials for the request could not be obtained
     */
    WebClient.RequestHeadersSpec<?> authenticate(WebClient.RequestHeadersSpec<?> request);

    /**
     * Called after the receiver rejected a request with {@code 401 Unauthorized}, so that cached
     * credentials can be discarded before the request is retried. No-op by default.
     */
    default void onUnauthorized() {
        // no cached credentials to invalidate
    }
}
