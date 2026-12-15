package ch.admin.bj.swiyu.verifier.infrastructure.config;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

@Getter
@Setter
@ConfigurationProperties("application.security.monitoring.basic-auth")
public class MonitoringBasicAuthProperties {
    boolean enabled;
    String username;
    String password;

    @PostConstruct
    public void init() {
        if (enabled) {
            if (!StringUtils.hasLength(username)) {
                throw new IllegalArgumentException("Property application.security.monitoring.basic-auth.username can't be empty if monitoring.basic-auth.enabled is set.");
            }
            if (!StringUtils.hasLength(password)) {
                throw new IllegalArgumentException("Property application.security.monitoring.basic-auth.password can't be empty if monitoring.basic-auth.enabled is set.");
            }
        }
    }
}