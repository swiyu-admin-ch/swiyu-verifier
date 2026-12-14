-- V3.1.0__add_management_claimed_at.sql
-- EMC: Expand
-- Records when a verification was claimed for processing (state IN_PROGRESS). A claim left behind by an
-- instance that died while processing can then be taken over by a retry of the wallet once it is older
-- than VERIFICATION_CLAIM_TIMEOUT_SEC, instead of blocking the verification until it expires.
-- Nullable, as existing rows and claims made by previous versions carry no claim time; such claims are
-- never taken over.
ALTER TABLE management
    ADD COLUMN claimed_at TIMESTAMP WITH TIME ZONE;
