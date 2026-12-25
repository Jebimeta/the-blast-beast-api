-- =====================================================================
-- The Blast Beast — autenticación en dos pasos (TOTP)
-- PostgreSQL 16+
-- =====================================================================

alter table users
    add column totp_secret         varchar(512),
    add column totp_enabled        boolean not null default false,
    add column totp_last_used_step bigint,
    add constraint chk_users_totp_consistency
        check (not totp_enabled or totp_secret is not null);

comment on column users.totp_secret is 'Secreto TOTP cifrado con AES-256-GCM';
comment on column users.totp_enabled is 'Si la autenticación en dos pasos está activada';
comment on column users.totp_last_used_step is 'Último paso TOTP consumido para impedir la reutilización';

-- ---------------------------------------------------------------------
-- Códigos de recuperación de un solo uso
-- ---------------------------------------------------------------------
create table user_recovery_codes (
    id         bigint generated always as identity primary key,
    user_id    bigint      not null references users (id) on delete cascade,
    code_hash  varchar(64) not null,
    used_at    timestamptz,
    created_at timestamptz not null default now(),
    constraint uq_user_recovery_codes unique (user_id, code_hash)
);

comment on table user_recovery_codes is 'Códigos de recuperación de 2FA, hash HMAC-SHA256 y de un solo uso';

create index idx_user_recovery_codes_user on user_recovery_codes (user_id);
