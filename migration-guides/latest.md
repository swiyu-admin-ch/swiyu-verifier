# Migration Guide: v5.0.x → main

This guide covers changes on `main` since v5.0.x. For the breaking changes introduced in v5.2.0
(strict DCQL `trusted_authorities` validation, rejected DCQL `meta` fields, and non-paginated Trust
Registry endpoints), see [`guide-5.1.x-to-5.2.x.md`](guide-5.1.x-to-5.2.x.md).

## Migration checklist

### Business verifier / application logic changes

- [ ] Remove usage of `jwt_secured_authorization_request` when creating a new verification request.
- [ ] Replace `did:tdw` DIDs with `did:webvh` DIDs in verification requests (DCQL `trusted_authorities`
      and `accepted_issuer_dids`), and ensure `VERIFIER_DID` (if configured) uses `did:webvh`.

### Operator / DevOps changes

- [ ] Ensure `ACCEPTED_REGISTRY_HOSTS` is explicitly configured with a non-empty, comma-separated list
      of registry hosts. Leaving it empty to accept all hosts is no longer supported.

## Breaking changes

Work through every applicable item in this section.

### 1. `did:tdw` support removed

**Before (5.2.x):** The verifier accepted `did:tdw` and `did:webvh` DIDs, for example in DCQL
`trusted_authorities`, `accepted_issuer_dids`, or as the verifier DID.

**After (main):** With the upgrade to `generic-java-lib` 4.0.0, only `did:webvh` is supported.
`did:tdw` DIDs are rejected by validation and can no longer be resolved.

**Action required:** Replace all `did:tdw` DIDs with their `did:webvh` equivalents:

```json
// Before (5.2.x)
{
  "trusted_authorities": [
    {
      "type": "did",
      "values": ["did:tdw:<scid>:www.example.com"]
    }
  ]
}

// After (main)
{
  "trusted_authorities": [
    {
      "type": "did",
      "values": ["did:webvh:<scid>:www.example.com"]
    }
  ]
}
```

Also check `accepted_issuer_dids` and the configured verifier DID (`VERIFIER_DID`).

### 2. `ACCEPTED_REGISTRY_HOSTS` can no longer be empty

**Before (5.2.x):** An empty `ACCEPTED_REGISTRY_HOSTS` meant that all registry hosts were accepted.

**After (main):** `application.accepted-registry-hosts` must not be empty; an explicitly empty value
fails validation at startup, and the accept-all fallback has been removed.

**Action required:** Configure at least one registry host, including the sandbox hosts if required:

```yaml
environment:
  ACCEPTED_REGISTRY_HOSTS: "status-reg.trust-infra.swiyu.admin.ch,identifier-reg.trust-infra.swiyu.admin.ch"
```

If the variable is not set, the production defaults above are used.

## Non-breaking changes worth knowing

- `vqps_jti` can be set on create-verification requests to reference an already-published verification
  query public statement by its UUID `jti`. It is mutually exclusive with `verification_purpose` and
  resolves the vqPS via `GET /api/v2/verification-query-public-statement/{jti}` on the Trust Registry
  Data Service API. The request must still include `dcql_query`.
- `client_metadata.client_id` in the request object now always matches the effective `client_id` claim,
  including per-verification `verifier_did` overrides.
