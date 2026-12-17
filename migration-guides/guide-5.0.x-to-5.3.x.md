# Migration Guide: v5.2.x to v5.3.x

Based on the **[NEXT]** section in `CHANGELOG.md`.

## Compatibility summary

- **Wallets / OID4VP clients:** no changes.
- **Business verifier:** OAuth2 is enabled by default; DPoP enabled by default.

## Changes requiring attention

### 1. Monitoring requires OAuth2 by default

`MONITORING_OAUTH_RESOURCE_SERVER_ENABLED` and `MONITORING_DPOP_RESOURCE_SERVER_ENABLED` default to `true`.
To use OAuth configure `SPRING_SECURITY_OAUTH2_RESOURCESERVER_*` options, as documented
in [Readme](../README.md#Security).
DPoP is additive and can be disabled while still using OAuth.

If the monitoring endpoints should be public set `MONITORING_OAUTH_RESOURCE_SERVER_ENABLED=false`.

### 2. Management OAuth2/DPoP default to on

`OAUTH_RESOURCE_SERVER_ENABLED` and `DPOP_RESOURCE_SERVER_ENABLED` default to `true`.
To use OAuth configure `SPRING_SECURITY_OAUTH2_RESOURCESERVER_*` options, as documented
in [Readme](../README.md#Security)
DPoP is additive and can be disabled while still using OAuth.

### 3. Renamed properties

| Old                            | New                                            |
|--------------------------------|------------------------------------------------|
| `monitoring.basic-auth.*`      | `application.security.monitoring.basic-auth.*` |
| `webhook.api-key-header/value` | `webhook.auth.basic.header/value`              |

Environment variables unchanged (`MONITORING_BASIC_AUTH_*`, `WEBHOOK_API_KEY_*`).

### 4. Webhooks: optional OAuth2

`WEBHOOK_AUTH_TYPE=NONE|BASIC|OAUTH2` (if not set: `BASIC` if `WEBHOOK_API_KEY_HEADER` is set, else `NONE`).
OAuth2 uses `client_credentials` configured via `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_WEBHOOK_*` and
`SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_WEBHOOK_TOKENURI`; registration id via `WEBHOOK_OAUTH2_REGISTRATION_ID`
(default `webhook`).

- Token cached; `401` retried once with a refreshed token; token endpoint failures keep the event (at-least-once).
- No DPoP for outbound webhooks.
