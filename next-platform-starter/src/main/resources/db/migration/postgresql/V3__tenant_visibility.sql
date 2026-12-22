-- Whether a tenant is listed on the pre-sign-in directory. Existing rows default to PUBLIC: the historical
-- answer, so a deploy that never touches this column behaves exactly as before.
ALTER TABLE tenant ADD COLUMN visibility VARCHAR(8) NOT NULL DEFAULT 'PUBLIC'
    CHECK (visibility IN ('PUBLIC', 'HIDDEN'));
