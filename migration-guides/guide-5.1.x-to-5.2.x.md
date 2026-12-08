# Migration Guide: 5.1.x → 5.2.x

This guide helps you migrate from **5.1.x** to **5.2.x** of the Swiyu Verifier Service.

It is based on the **[5.2.0]** section in `CHANGELOG.md`. Most changes are
non-breaking; the items below may require action by business verifiers and operators.

## Compatibility summary

- **Wallets / OID4VP clients:** No breaking changes.
- **Business Verifiers:**
    - DCQL `trusted_authorities` are now strictly validated (`type` must be `did`, `values` must be
      valid bare `did:tdw` / `did:webvh` DIDs); invalid requests are rejected with HTTP 400.
    - DCQL credential query `meta` now rejects `type_values` and `doctype_value` with HTTP 400;
      only `vct_values` (SD-JWT VC) is supported.
    - Error responses now respect the `Accept` header.
    - `accepted_issuer_dids` is deprecated (still accepted); use DCQL `trusted_authorities` instead.
- **Operators / DevOps:**
    - The verifier now uses the non-paginated Trust Protocol 2.0 endpoints
      (`getNewestPiaTS` / `getNewestPvaTS`) for the trust registry sidechannel.
      Ensure the configured trust registry (`SWIYU_TRUST_REGISTRY_API_URL`) supports them.
    - New optional environment variable `DEEPLINK_SCHEMA` (default `swiyu-verify`) can be used to
      customize the verification deeplink scheme.

## Breaking changes

Work through every applicable item in this section.

### 1. DCQL `trusted_authorities` strictly validated (HTTP 400)

**Before (5.1.x):** `type` was not checked and `values` were not validated as DIDs — any non-empty
strings were accepted. This was a bug: the fields were documented as requiring `did` and valid
`did:tdw` / `did:webvh` DIDs, but the validation annotations were missing/incomplete.

**After (5.2.0):**
- `type` must be exactly `did`.
- `values` must contain valid bare `did:tdw` or `did:webvh` DIDs, e.g. `did:webvh:<scid>:www.example.com`.
  DID URL parameters, paths and fragments (e.g. `#assert-key-01`) are rejected, because trusted
  authorities are matched against the issuer DID only.

**Action required:** Review your DCQL queries; fix any `trusted_authorities` that do not conform.
Remove the fragment/key ID from DIDs used as trusted issuers. Requests that were accepted by mistake
in 5.1.x will now fail with HTTP 400.

### 2. DCQL `meta` rejects `type_values` and `doctype_value` (HTTP 400)

**Before (5.1.x):** The fields were accepted (and ignored / partially supported).

**After (5.2.0):** Providing `type_values` or `doctype_value` fails validation with HTTP 400.
Only `vct_values` is supported (SD-JWT VC format).

**Action required:** Remove `type_values` / `doctype_value` from your credential queries.

### 3. Trust Registry must support non-paginated Trust Protocol 2.0 endpoints

**Before (5.1.x):** The verifier used the paginated `listPiaTS` / `listPvaTS` endpoints.

**After (5.2.0):** The verifier uses the non-paginated `getNewestPiaTS` / `getNewestPvaTS` endpoints.

**Action required:** If you operate your own trust registry sidechannel, make sure it implements the
non-paginated endpoints. The default swiyu trust registries support them.

## Non-breaking changes worth knowing

- `accepted_issuer_dids` is deprecated but still works; its DIDs are added as `trusted_authorities`
  of type `did` to credential queries without any.
- `DEEPLINK_SCHEMA` environment variable added (default `swiyu-verify`).
- Empty VP token submissions are rejected with `INVALID_PRESENTATION_SUBMISSION` (bug fix).
- Status list URLs are validated to use HTTPS after URL rewriting as well.
- Upgrade to Spring Boot 4.2.0 / Spring Cloud 2026.0.0 (internal).
