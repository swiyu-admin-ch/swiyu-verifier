package ch.admin.bj.swiyu.verifier.infrastructure.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * These properties control the security behaviour of the management endpoint (the endpoint the business component interacts with)
 */
@Validated
@Data
@ConfigurationProperties(prefix = "application.security.management")
public class ManagementEndpointSecurityProperties {
    /**
     * Flag controlling that usage of oauth resource server is enforced.
     * When not set and no OAuth is configured the management endpoints are unprotected
     */
    private boolean oauthResourceServerEnabled;
    /**
     * Whether the management API additionally accepts DPoP-bound access tokens (RFC 9449)
     * alongside Bearer tokens. Requires the authorization server to issue DPoP-bound
     * tokens (cnf.jkt claim, or cnf.jkt in the introspection response for opaque tokens).
     * Disabled by default to preserve backwards compatible Bearer-only behavior.
     */
    private boolean dpopResourceServerEnabled;
}
