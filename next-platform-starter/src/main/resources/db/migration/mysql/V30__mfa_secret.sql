-- V30: one TOTP registration per account (roadmap M5, design in docs/T207-mfa-totp.md).
--
-- The row is global, like app_user: a second factor belongs to the person, not to a tenant they happen to be
-- standing in, and login has to check it before a tenant is picked. confirmed_at is NULL between "the secret was
-- shown" and "the person proved they can produce a code"; login treats that state as not enrolled.
--
-- secret_ciphertext holds an AES-GCM envelope, never the Base32 secret: whoever can read this table must not be
-- able to generate codes. last_used_step is the replay guard and is spent by one conditional UPDATE.

CREATE TABLE app_user_mfa (
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    secret_ciphertext VARCHAR(512) NOT NULL,
    confirmed_at_epoch_millis BIGINT NULL,
    last_used_step BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (user_id)
) ENGINE = InnoDB;
