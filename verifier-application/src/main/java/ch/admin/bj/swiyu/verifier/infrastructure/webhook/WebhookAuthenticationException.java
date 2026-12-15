package ch.admin.bj.swiyu.verifier.infrastructure.webhook;

import java.io.Serial;

/**
 * Thrown when the credentials for an outgoing webhook callback request cannot be obtained,
 * e.g. because the OAuth2 token endpoint is unavailable or rejected the client.
 * <p>
 * The pending callback event is kept and retried on the next scheduled run.
 */
public class WebhookAuthenticationException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;
    
    public WebhookAuthenticationException(String message) {
        super(message);
    }

    public WebhookAuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}