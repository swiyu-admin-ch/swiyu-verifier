package ch.admin.bj.swiyu.verifier.infrastructure.webhook;

import ch.admin.bj.swiyu.verifier.service.webhook.WebhookRequestAuthenticator;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Applies no authorization to outgoing webhook callbacks ({@code webhook.auth.type=NONE}).
 */
public final class NoOpWebhookRequestAuthenticator implements WebhookRequestAuthenticator {

    @Override
    public WebClient.RequestHeadersSpec<?> authenticate(WebClient.RequestHeadersSpec<?> request) {
        return request;
    }
}
