package ch.admin.bj.swiyu.verifier.infrastructure.webhook;


import ch.admin.bj.swiyu.verifier.service.webhook.WebhookRequestAuthenticator;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Applies a static API key header to outgoing webhook callbacks ({@code webhook.auth.type=BASIC}).
 */
public final class BasicApiKeyAuthenticator implements WebhookRequestAuthenticator {

    private final String header;
    private final String value;

    public BasicApiKeyAuthenticator(String header, String value) {
        this.header = header;
        this.value = value;
    }

    @Override
    public WebClient.RequestHeadersSpec<?> authenticate(WebClient.RequestHeadersSpec<?> request) {
        return request.header(header, value);
    }
}
