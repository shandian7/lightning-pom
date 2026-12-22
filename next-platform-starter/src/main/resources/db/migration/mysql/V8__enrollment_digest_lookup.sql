-- V8: one code, one tenant, and the database is the only place that can say so.
--
-- A machine that has never been enrolled knows nothing but its one-time code: it cannot name a tenant, and
-- asking it to would mean trusting a caller-supplied tenant id before anybody had been authenticated. So the
-- code is looked up by its digest alone, and the row it resolves to is what decides the tenant.
--
-- That is only safe while a digest belongs to at most one row. The table's key was (tenant_id, digest), which
-- allowed two tenants to mint the same digest and would have made the lookup a coin toss. The codes are
-- 256-bit randoms, so this index cannot realistically reject a legitimate pair — and if it ever did, the
-- refusal happens at issue time, loudly, rather than later as a machine enrolled into the wrong tenant.

CREATE UNIQUE INDEX ux_enrollment_code_digest ON enrollment_code (digest);
