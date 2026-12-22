# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

# [NEXT]

## Added
- Support referencing an already-published verification query public statement by `vqps_jti` when creating a verification `(swiyu-verifier #478)`
- Added `DB_IDLE_IN_TRANSACTION_TIMEOUT` (default `120s`), which sets PostgreSQL's
  `idle_in_transaction_session_timeout` on every pooled connection, so a paused or hung instance no longer
  holds row locks until its connection is closed. An init SQL configured via
  `SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL` keeps working `(#1589)`
- Added `SWIYU_TMS_TOKEN_REFRESH_WAIT_TIMEOUT` (default `PT30S`) and `SWIYU_TMS_TOKEN_REFRESH_LOCK_AT_MOST_FOR`
  (default `PT2M`) to configure the TMS access token refresh after a rejected token `(#1589)`

## Changed
- The distributed TMS token refresh lock is now held for at most 2 minutes instead of 10 minutes, so
  another instance can take over sooner if the instance refreshing the token dies `(#1589)`
- ACCEPTED_REGISTRY_HOSTS cannot be left empty anymore to accept all registry hosts. `(#1599)`
- Removed support for `did:tdw` with the upgrade to `generic-java-lib` 4.0.0 `(#1525)`

## Fixed
- Webhook callbacks that were already delivered are no longer sent again when the delivery round fails
  later on (e.g. lost database connection). Each event is now sent and marked as delivered in its own
  transaction, events are sent oldest first, and a round stops at the first event the endpoint cannot be
  reached for. Delivery remains at-least-once, so receivers must still handle duplicates `(#1589)`
- When the TMS rejected the vqPS access token, only the instance that got the refresh lock received a new
  token and requests on all other instances failed immediately. They now wait for the new token and
  reuse a token that another instance has already refreshed instead of refreshing it again. The new
  token is committed before the refresh lock is released, and the rejected response is released before
  the request is retried `(#1589)`
- `client_metadata.client_id` in the request object now always matches the effective `client_id` claim, including per-verification `verifier_did` overrides `(#1791)`

# [5.2.1] - 2026-12-15

## Fixed
- Securosys Primus HSM Ed25519 keys (non-`EdECPrivateKey` implementations) are no longer rejected as "Unsupported key type" by upgrade to generic-java-lib 3.5.2 
- The signing key health check now also verifies Ed25519 signatures instead of only elliptic curve signatures `(#1728)`


# [5.2.1] - 2026-12-15

## Fixed
- Securosys Primus HSM Ed25519 keys (non-`EdECPrivateKey` implementations) are no longer rejected as "Unsupported key type" by upgrade to generic-java-lib 3.5.2 
- The signing key health check now also verifies Ed25519 signatures instead of only elliptic curve signatures `(#1728)`

# [5.2.0] - 2026-12-08

## Added
- Added `DEEPLINK_SCHEMA` environment variable to the environment configuration and sample compose file `(#1648)`
- Service version is now included in the application logs `(#807)`
- Added Spring Boot Zipkin tracing (traceId/spanId) support `(#1382)`

## Changed
- DCQL `trusted_authorities` are now validated more strictly: `type` only accepts `did` and `values` must
  contain valid `did:tdw` or `did:webvh` DIDs, e.g. `did:webvh:<scid>:www.example.com` `(#1606)`
- DCQL credential query `meta` now rejects the unsupported fields `type_values` and `doctype_value` with
  HTTP 400 instead of accepting them silently; only `vct_values` for the SD-JWT VC format is supported `(#1606)`
- Update Trust Protocol API, fixing issues with pagination `(#1604)`
- Upgraded to Spring Boot 4.2.0 and Spring Cloud 2026.0.0 `(#1502)`
- Redirect URI descriptions in the API are no longer marked as experimental `(#1502)`

## Deprecated
- `accepted_issuer_dids` is deprecated and marked to be removed in favour of the DCQL `trusted_authorities` of the credential queries.
  It is still accepted and its DIDs are added as `trusted_authorities` of type `did` to credential queries
  that do not define any `(#1606)`

## Fixed
- Status list URLs are now validated to use HTTPS after URL rewriting as well, so a rewrite that
  downgrades a status list URL to HTTP is rejected in addition to the HTTPS requirement on the
  issuer-provided URL `(#1215)`
- Empty VP token submissions for a requested credential are now rejected with `INVALID_PRESENTATION_SUBMISSION` instead of being silently accepted `(#1212)`
- Aligned Netty dependencies on 4.2.21.Final `(#424)`
- Responses will respect accept header, not sending application/json when it is not supported `(#1658)`


# [5.1.0] - 2026-11-10

## Changed
- In response for verification only requested values are returned in new field `dcql_response`. `(#1201)`
- Update default sizes for encrypted messages to be in MB as in swiss-profile instead of MiB `(#1397)`
- jwt_secured_authorization_request is now deprecated and marked for removal, as it is not used anymore. JWT-Secured Authorization Request are always used. `(#1212)` 

## Fixed
- Updated validation of `trusted_authorities` to be compliant with OID4VP specification `(#1401)`
- Missing `vct_values` or `meta` in a DCQL credential query now returns HTTP 400 instead of HTTP 500 `(#524)`
- Fail early strategy when mgmt is expired and return 410 `(#1214)`
- Regression regarding SCID linkage between webvh and did document by updating to did-resolver 2.10.1 `(#1516)`
- Callback dispatching no longer aborts event processing on connection errors `(#215)`
- Fixed primary key index of the management table `(#511)`


# [5.0.1] - 2026-10-15

- Fix hsm key selection with override `(#1404)`

# [5.0.0] - 2026-10-12

## Added
- After completed verification the received VP tokens and verification results are now returned for audit and additional business logic purpose `(#908)` & `(#1090)`
- [Non-breaking if config not changed] Added new configurations for `application.signing-keys` to allow
  specifying multiple signing keys, to prepare the did:tdw to did:webvh
  migration. If the config is not changed as it is the list uses the default signing-key and verification-method. With
  this change multiple keys can be used with the config-override. Default signing is not changed.
- Documented missing HTTP response codes (405, 406, 410, 500 for `GET /oid4vp/api/request-object/{request_id}`; 408, 410, 415, 500 for `POST /oid4vp/api/request-object/{request_id}/response-data`) in `openapi.yaml` `(#1165)`
- Support for DCQL Trusted Authorities which can be provided as part of the wallet. When using `accepted_issuer_dids` to establish 
  trust to the issuer ensure that the provided DCQL `trusted_authorities` match the DIDs provided there. 
  If not set in the DCQL query and using `accepted_issuer_dids`, the `trusted_authorities` will be automatically be filled 
  from `accepted_issuer_dids` to allow wallets to filter possible credentials. `(#1177)`

## Changed
- Migrated build to Java 25 (LTS) and upgraded to Spring Boot 4.1.1 to officially support the new JDK LTS release `(#1019)`
- Updated the Docker base images (`Dockerfile` and `Dockerfile.dhi`) to Eclipse Temurin 25 JRE (`eclipse-temurin:25-jre-ubi10-minimal`) so container images now require and ship a Java 25 runtime. `(#1019)`
- Verification now throws an Error if a Trust Anchor is provided but no Trust Registry is configured. `(#1090)`
- Audit information (`vp_token`, `credential_subject_data`, `credential_evaluation`) is now omitted from the management API response by default and must be explicitly enabled via the new `additional-audit-information.*` configuration flags (`ADDITIONAL_AUDIT_INFORMATION_VP_TOKEN_ENABLED`, `ADDITIONAL_AUDIT_INFORMATION_CREDENTIAL_SUBJECT_DATA_ENABLED`, `ADDITIONAL_AUDIT_INFORMATION_CREDENTIAL_EVALUATION_ENABLED`), each defaulting to `false`. `(#1321)`
- Integrates `swiyu-sdjwt-verifier` to replace parts of the verification logic `(#873)`
- Moved declaration of Trust Anchor from CreateVerifiationRequest to application properties set with environment variable `SWIYU_TRUST_ISSUER_DID` and limited it to one as Trust Protocol `(#1319)`
- Allow creation of Verifications without source of trust if trust verification will be done later `(#1319)`
- Replaced placeholder digest with pointer record `DisclosureNotProvided` so missing values can be detected `(#1258)`

## Fixed
- Fixed uncaught `RuntimeException`s during presentation verification (e.g. DID resolution failures) leaving the verification session stuck in `IN_PROGRESS` instead of being marked `FAILED` `(#1290)`
- Check if `sub` claim matches the status list-uri in the cache to fail fast in addition to the check in the verification process (#1207)
- Check correctness of the status list header and reset cache accordingly `(#1235)`
- - Check if trust statement issuer matches the issuer of the status list `(#1210)`
- Fixed vqPS registration to use the verifier DID from `configuration_override.verifier_did` `(#1338)`
- Prevent redirectUris with fragment `(#EIDOMNI-1352)`
- Calls to closed verifications no longer create a webhook callback `(#1386)` 
- Fixed a bug that caused Trust Anchor DID to be published on Trust Registry `(#1395)` 

## Removed

- Trust Protocol 1.0 and associated logic has been removed `(#1319)`
- Removed deprecated application properties `caching.jwk-cache-ttl` and `caching.trust-cache-ttl`

# [4.2.0] - 2026-08-21

## Changed
- Wallet response is now added to the verification management object instead of `client_rejection` as default. `(#1189)`
- `VERIFICATION_PROOF_TIME_WINDOW_MS` environment variable renamed to `VERIFICATION_PROOF_TIME_WINDOW_SEC` to reflect the correct unit (seconds) `(#1132)`
- Updated to Jackson 3 `(#944)`
- Changed nonce implementation to use UUIDs, matching the issuer's implementation `(#1133)`
- Renamed cache properties to be more descriptive:`(#1227)`
  - Renamed `caching.status-list-cache-ttl` -> `caching.status-list-cache-ttl-ms`
  - Renamed `caching.jwk-cache-ttl` -> `caching.jwk-cache-ttl-ms`
  - Renamed `caching.trust-cache-ttl` -> `caching.trust-cache-ttl-ms`

## Fixed
- Mitigated JWE decompression bomb vulnerability: added a `MAX_DECOMPRESSED_PAYLOAD_LENGTH` defense-in-depth limit that rejects oversized decrypted/decompressed payloads before JSON parsing (#1117)
- Fixed unhandled exceptions in DCQL presentation processing by correctly rejecting invalid or missing vp_token payloads with an invalid_presentation_submission error `(#1120)`
- Fixed incorrect usage of cache times (incorrect usage of seconds vs milliseconds) in the `StatusListResolverAdapter` additionally fixes expireAfterRead with correct return `(#1227)`
- Fixed metadata samples to contain correct alsgs for vp-formats and -keybindings. Structure of the metadata is also adjusted. `(#1131)`
- Fixed `redirect_uri` validation to reject non-absolute URIs and only accept absolute URIs with a `session_nonce` parameter. `(#1249)`
- Check dcql format with vp_token header type. Throws error if the format is not correct. `(#1118)`
- Hardened SD-JWT verification, status list resolution and trust statement validation against unexpected runtime errors thrown by underlying libraries `(#1202)`

## Added
- Added redirect functionality to the verifier to allow the wallet to redirect the user after verification is completed. `(#1060, #1061)`
    - Added `redirect_uri` to the `CreateVerificationManagementDto` to allow the wallet to redirect the user after verification is completed. `(#1060)`
    - Added `redirect_uri` with `response_code` to the `VerificationResponseDto` to allow the wallet to redirect the user after verification is completed. `(#1061)`
    - Updated `Management` entity to include `redirect_uri` and `response_code` to allow the wallet to redirect the user after verification is completed. `(#1061)` -> Changes are non-breaking as the new fields are optional and will be null if not set.
    - Added additional check when retrieving the result. If `redirect_uri` is present but `response_code` is null or does not match, a `VerificationNotFoundException` is thrown. `(#1062)`
- Added support for the EdDSA signature algorithm via the shared signature library `(#1051)`
- Added template replacement support for the OpenID client metadata configuration `(#1153)`

## Fixed
- Check dcql format with vp_token header type. Throws error if the format is not correct. (#1118)

# [4.1.1] - 2026-07-24
## Added
- Added `expiryMustBePresent` or `verification.expiry-must-be-present` configuration property to control whether the expiry must be present in the verification (
  default is true) `(#1192)` This can be set to false for compatibility with older issuers status lists (for example
  bcs) but should be used with caution.

# [4.1.0] - 2026-07-22

## Added
- Static compliance checks for Swiss Profile conformance on OID4VP endpoints (#829):
    - Add `profile_version` and `encrypted_response_enc_values_supported` fields to Request Object DTO to comply with Swiss Profile requirements (#829).
    - Mark `vp_formats` as a required field in `OpenidClientMetadataDto` (#829).
    - Update Response Data endpoint to return `ResponseEntity<Map<String, Object>>` instead of `void` and document the `application/json` response body schema in OpenAPI (#829).
- Verification of Trust Statements with Status Lists using caching according to exp, ttl or maximum cache ttl.

## Changed
- New default value for `MAX_COMPRESSED_CIPHER_TEXT_LENGTH` is 20MiB
- Moved Status List Verification to shared generic library (#1010)
- Improved trust statement list validation to continue processing valid trust statements even when individual statements are faulty (#1010)
- Updated swiyu-generic-library to 1.8.3
- Updated public key handling to use JWK directly instead of JWKSet for signature verification
- Improved public key resolution by centralizing the logic (removed logic using JWK iss logi)

## Fixed
- Added client_id with prefix to all JWTs created by the verifier and also added the correct one to the initial verification deeplink (#1175)
- Fixed type of `VerificationPurpose`, `ConfigurationOverrideDto` and `OpenIdClientMetadataVpFormatSdJwt` in openapi.yaml to `type: object` (#1174)

# [4.0.0] - 2026-07-08

## Added
- **Security:** Published container images (hardened and unhardened variants) are now automatically signed with
  [Cosign](https://docs.sigstore.dev/) using keyless OIDC signing in the GitHub Actions build workflow. Signatures are
  bound to the immutable image digest and published to the Sigstore transparency log, allowing consumers to verify image
  authenticity via `cosign verify` (#838).
- Integrate `pgpverify-maven-plugin` to cryptographically verify PGP signatures of all third-party dependencies during the build. The build fails if an artifact has no signature or an invalid signature. PGP keys are cached in CI/CD to avoid redundant downloads `(#836)`.
- Add additional check if `verification_purpose.purpose_name` and `verification_purpose.purpose_description` contain the necessary default keys `(#1113)`.
- SBOM generation is now enabled in the Docker build and release pipeline `(#1004, #1104)`.

## Removed
- Removed the ` client_id_scheme` from the application configuration as it is no longer used and replaced by the `client_id_prefix` configuration property with default value `decentralized_identifier`, which can be changed or set to null. Therefore, the `client_id` will be `${client_id_prefix}:${client_id}` `(#654)`.
- Removed the vars `SWIYU_TRUST_REGISTRY_CUSTOMER_KEY` and `SWIYU_TRUST_REGISTRY_CUSTOMER_SECRET` as they are not required by the read-only trust registry `(#1075)`.

## Fixed
- update casting logic which was fixed in sdjwt library v1.9 `(#1057)`.
- update `DcqlClaimDto` to prevent business verifier to send an empty `values` list (which is not allowed by the spec) `(#1069)`.
- check `_sd_alg` value in SD-JWT verifier to ensure it is a supported algorithm (currently only `sha-256` is supported) `(#1065)`.
- Add basic guard for to stop terminal verification results being overwritten `(#988)`.
- Limited the number of vcs sent with the multiple flag to 1 as the flow is not supported yet. The verifier will reject the request if more than 1 vcs are sent `(#533)`.
- unify JWK_CACHE and PUBLIC_ISSUER_KEY_CACHE into JWK_CACHE. This depricates the environment variable ISSUER_PUBLIC_KEY_CACHE_TTL_MILLI. It is used for now as fallback value for JWK_CACHE_TTL_MILLI so existing deployments will not be broken by this fix `(#987)`.
- Add ttl based cache evict for trust statements (until proper caching concept is ecosystem-wide implemented) `(#987)`.
- State provided in response is now also acceted when using direct_post.jwt as part of the jwt `(#1128)`.

## Changed
- oauthState must be sent in verification response otherwise the verifier rejects the response `(#692)`.
- When fetching an expired Verification Management Object, will now return an error instead of returning it one last time `(#986)`.
- Uses A256GCM instead of A128GCM for encryption `(#875)`.

# [3.0.2] - 2026-06-12

## Fixed
- update didresolver to 2.8.2

# [3.0.1]

## Fixed
- update Netty version to 4.2.15.Final to address CVE

## [3.0.0]

### Added
- **On-the-Fly vqPS Registration (Trust Protocol 2.0):** The verifier can now automatically register Verification Query Public Statements (vqPS) with the Trust Management System (TMS) when a new verification session is created. This is an optional feature and requires the following new environment variables to be set `(#868)`.
- **New `verification_purpose` field on `POST /management`:** The management API now accepts an optional `verification_purpose` object containing `scope`, `purpose_name` (localized map) and `purpose_description` (localized map). When provided together with `SWIYU_TMS_AUTHORING_URL`, the verifier registers or reuses a vqPS for the given purpose and injects it into the signed Authorization Request sent to the wallet `(#868)`.
- **Trust Protocol 2.0 support**, automatically fetching trust statements from the configured api url SWIYU_TRUST_REGISTRY_API_URL with in-memory caching `(#844, #884)`.
  (Note: Ensure that Trust Protocol 2.0 is supported by the other ecosystem components you use before integrating this feature)
- Support using Trust Protocol 2.0 as source of trust instead of manually maintaining a list of trusted dids.
  This requires setting trust anchors with the correct trust regirsty url to ensure trust statements are not from the wrong source `(#844)`.
- OAuth 2.0 state parameter is now included in request object. Will not be enforced yet to allow wallet to adopt it
- Added possibility to configure the `maxCompressedCipherTextLength` for the JWE encryption of the VP response. The default value is 100000, which is sufficient for most cases and should only be changed in very exclusive scenarios.
- **Recursive SD-JWT disclosure** resolution and validation:
  - Resolve nested `_sd` entries in objects and arrays, inserting claim name/value pairs from disclosures at the `_sd` level and recursively processing the inserted values `(#696)`.
- Added `Swiss Government Root CA VI` to image `(#683)`.
- All four runtime health checks can now be individually disabled via configuration (see `management.health.*` properties) `(#949)`:
  - `SIGNING_KEY_VERIFICATION_ENABLED` – disables the signing-key verification check (default: `true`). Set to `false` when using dynamic key management without a statically configured `DID_VERIFICATION_METHOD`. When disabled, the check reports `UP` with detail `signingKeyVerificationMethod: disabled`. The check also automatically reports `UP` (detail: `not configured`) when `DID_VERIFICATION_METHOD` is empty.
  - `CALLBACK_HEALTH_ENABLED` – disables the stale-callback check (default: `true`).
  - `STATUS_REGISTRY_HEALTH_ENABLED` – disables the status-registry accessibility check (default: `true`).
  - `IDENTIFIER_REGISTRY_HEALTH_ENABLED` – disables the identifier-registry DID-resolution check (default: `true`).

### Fixed
- Allow hsm key id and key pin to be overridden individually `(#947)`.
- Remove $.client_metadata.client_id, it is an unsued remnant from an earlier version which was still required to be set `(#951)`.
- Fixed a TOCTOU race condition on the VP response endpoint (`direct_post`, `direct_post.jwt`) that allowed two concurrent wallet submissions for the same session to both be accepted, leading to non-deterministic verification results `(#962)`.
- Fixed JWK parsing for JWK sets with prepended issuer DID `(#978)`.
- Fixed permanent override behaviour for HSM configuration override `(#977)`.
- Fixed DCQL number handling and access modifiers in DCQL processing `(#879)`.
- Fixed handling of duplicated digests in SD-JWT verifier `(#883)`.
- Fixed null values being included in DCQL-DTOs `(#619)`.
- Fixed DCQL `multiple=false` default behaviour `(#800)`.
- Fixed cache condition in `StatusListResolverAdapter`.
- Fixed CA certificate handling in Dockerfile and entrypoint `(#683)`.

### Changed
- Documentation and examples updated to use `dc+sd-jwt` as the canonical SD-JWT VC media type
  (per draft-ietf-oauth-sd-jwt-vc-09 §A.2.1). The verifier continues to accept `vc+sd-jwt`
  on the credential `typ` header during the migration window `(#178)`.
- Renamed the configuration property `application.accepted-status-list-hosts` to
  `application.accepted-registry-hosts`.
- **Docker image:** the published image is now hardened. The default
  (unsuffixed) tag `ghcr.io/swiyu-admin-ch/swiyu-verifier:<tag>` builds from
  `dhi.io/eclipse-temurin:21-debian13`, runs as the pre-configured `nonroot` user
  and contains no shell. During a transition period the previous UBI-based image
  remains available under the `-unhardened` suffix
  (`ghcr.io/swiyu-admin-ch/swiyu-verifier:<tag>-unhardened`). Operators who cannot
  immediately adopt the hardened runtime **must pin to the `-unhardened` tag** until
  they have completed the migration steps in
  [`migration-guides/v2.x-to-v3.0.0.md`](migration-guides/v2.x-to-v3.0.0.md);
  the `-unhardened` variant will be removed in a later release. `(#834)`.
- **Migrated to Spring Boot 4.0.6** (Spring Framework 7) `(#537)`:
  - Upgraded Spring Cloud to 2025.1.1 and springdoc-openapi to 3.0.0.
  - Added dedicated starters for extracted autoconfiguration modules: `spring-boot-starter-webclient`,
    `spring-boot-starter-flyway`, `spring-boot-jackson2`, and `spring-boot-health`.
  - Retained Jackson 2 (`com.fasterxml.jackson`) via `spring-boot-jackson2` and
    `spring.http.converters.preferred-json-mapper=jackson2` (Boot 4 defaults to Jackson 3).
  - Replaced `HttpStatus` with `HttpStatusCode` in `ApiErrorDto` and `StatusListResolverAdapter` to support
    non-standard HTTP status codes no longer present in the `HttpStatus` enum in Spring Framework 7.
  - Removed `@Configuration` from `@ConfigurationProperties` classes (`CacheProperties`, `UrlRewriteProperties`,
    `VerificationProperties`, `ApplicationProperties`) to prevent CGLIB proxy conflicts with Lombok.
  - Removed `CacheManagerCustomizer` implementation from `CacheCustomizer` (API removed in Spring Boot 4);
    cache names are now configured directly in `CachingConfig`.
  - Migrated health contributor imports to `org.springframework.boot.health.contributor`.
  - Upgraded Testcontainers to 2.0 (module artifacts renamed, e.g. `junit-jupiter` → `testcontainers-junit-jupiter`).
  - Replaced `@Mock` with `@MockitoBean` for Spring-managed beans in `@SpringBootTest` integration tests.

### Removed
- fabric8 dependency is removed due to incompatibility with spring boot 4. External configurations are now can still be used with the techniques described in https://docs.spring.io/spring-boot/reference/features/external-config.html For example using `spring.config.import` `(#970)`.
- **Dropped support for unsigned request objects** (not supported by profile anymore) `(#970)`.
- **Dropped support for SWIYU-API-Version 1**, which was using DIF Presentation Exchange. Now only DCQL can be used for verification as defined in OID4VP 1.0 `(#231)`.


## 2.3.0

### Added
- New endpoint `/actuator/env` to retrieve configuration details. This includes an actuator sanitizer and additional properties `(#433)`.
- Added health checks for `(#268)`:
    - Stale callbacks.
    - Status list (checks if endpoints listed in `management.endpoint.health.serviceRegistries` are reachable).
    - Status registry (resolves the DIDs listed in `management.endpoint.health.identifierRegistries`).
- Allow setting the used Database Schema with environment variable `POSTGRES_DB_SCHEMA` (default remains `public`) `(#604)`.
- Include Swiss Profile version indication in JWT-Secured Authorization Requests (JAR): added `profile_version` to the JWT header (swiss-profile-verification) `(#694)`.

### Fixed
- Fixed trust statement retrieval by setting the correct URL `(#535)`.
- Fixed DID resolving to support key fragment resolution and enhanced caching for JWKs instead of full DID documents `(#693)`.
- Allowed metadata access to the database by removing the database-migration init container `(#604)`.
- Added missing `ECDH-ES` algorithm claim to ephemeral JWKs `(#669)`.
- Added validation for `keyId` and `keyPin` presence when creating signer providers to prevent inconsistent input `(#498)`.
- Fixed VP token handling and trust validation, specifically for tokens ending with multiple tilde characters `(#371)`.

### Changed
- Removed the `version` property (value "1.0") from the Authorization Request and verifier metadata `(#694)`.
- Replaced RestClient with WebClient for outbound HTTP requests `(#363)`.
- Disabled the status list cache `(#401)`.
- Improved the error message on the `response-data` endpoint when using `direct_post.jwt` `(#260)`.
- Added a default value for `encrypted_response_enc_values_supported` to reduce ambiguity `(#663)`.
- Added default value fallback methods for `ConfigurationOverride` fields `(#564)`.

## 2.2.0

### Added

### Changed

- Breaking! Either `accepted_issuer_dids` or `trust_anchors must contain` a value. The list itself cannot be empty, as this would implicate that nothing is trusted.
  This is to improve security by avoiding misconfigurations that would lead to accepting any issuer.
- Status list resolving does no longer accept http urls for status lists. Only https urls are allowed now.
- Status Lists are no longer cached by default

## 2.1.0

### Added

- Updated ApiErrorDto and reused it for every error response. This allows for a more consistent error
  response structure. Possible breaking change could be that the `error_code` will be moved to details
- Added WebhookCallbackDto to openapi config schemas.
- Base functionality for DCQL, allowing using OID4VP v1 style along side legacy DIF PE to query credentials. 
  Verifiable presentations are validated and checked according to DCQL "credentials" query. 
  Currently only single credential submissions are supported. To maintain backwards compatibility with old wallet versions using DIF PE remains mandatory.
- Optional End2End encryption with JWE according to OID4VP 1.0. Default is currently still unencrypted to allow wallets to start supporting it. 
  Usage be chosen on verification request basis with new `response_mode` json attribute.  
- Updated didresolver dependency from 2.1.3 to 2.3.0


### Changed
- Allow both vc+sd-jwt (SD JWT VC Draft 05 and older) dc+sd-jwt (SD JWT VC Draft 06 and newer) for presented VC format 

## 2.0.0

### Added

- Optional callback as alternative for active polling for verification status.
- Optional OAuth security with bearer tokens on `/management` endpoints.
  It can be activated and configured via spring environment variables.
- 
### Changed

- client_metadata must now contain a vp_formats field otherwise the app will not start. A valid metadata example is:
```json
{
    "client_id": "your verifier did",
    "version": "1.0.0",
    "vp_formats": {
        "jwt_vp": {
            "alg": [
                "ES256"
            ]
        }
    }
}
```
- Breaking! updated url path to distinguish management (with `/management`) and oid4vp (with `/oid4vp`) urls
- Expanded the verificationClientErrorDto to allow `access_denied` code (the `client_rejected` code is still supported)
- Expanded `ManagementResponseDto` with an additional field `verification_deeplink` with a standard conform
  Authorization Request that can be presented to the wallet as qr-code. The default value for the deeplink schema is set
  to `swiyu-verify` but can be changed in the app-config.
- Splitting a POM into a parent POM with two submodules: one for the business service logic and the other for the
  infrastructure for the API. The module for the business logic now generates a JAR that can also be used for tests
  or implementations in other projects.
- Expanded verification endpoint to allow both the legacy cnf and the correct cnf format. Example of new cnf:

```json
{
    "cnf": {
        "jwk": {
            "kty": "EC",
            "crv": "P-256",
            "x": "TCAER19Zvu3OHF4j4W4vfSVoHIP1ILilDls7vCeGemc",
            "y": "ZxjiWWbZMQGHVWKVQ4hbSIirsVfuecCE6t4jT9F2HZQ"
        }
    }
}
```

- Using new `jwt_premature` error code when receiving a presentation where the `nbf` time has not yet been reached instead of `malformed_credential` 

## 1.0.1

### Changed

- Removed incorrect sentence from the README file with mentions of a non-existing env variable CLIENT_ID.
- Now only the env variable VERIFIER_DID is used to set the Verifier DID.

## 1.0.0

- Initial Release
- All values for VerificationErrorResponseCode are now in lowercase (previously uppercase).
  If you generate your classes from the API, it is recommended to regenerate them again.
  Otherwise, you can ignore case sensitivity (uppercase/lowercase) in your mapping for VerificationErrorResponseCode.