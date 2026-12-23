-- V30: one TOTP registration per account (roadmap M5, design in docs/T207-mfa-totp.md).
--
-- Same shape as the MySQL half; see that file for why the row is global and why the secret is sealed.

CREATE TABLE app_user_mfa (
    user_id VARCHAR(36) NOT NULL,
    secret_ciphertext VARCHAR(512) NOT NULL,
    confirmed_at_epoch_millis BIGINT NULL,
    last_used_step BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (user_id)
);
