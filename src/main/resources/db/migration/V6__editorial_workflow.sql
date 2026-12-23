-- =====================================================================
-- The Blast Beast — flujo editorial, previsualización, invitaciones y auditoría
-- PostgreSQL 16+
-- =====================================================================

-- ---------------------------------------------------------------------
-- Artículos: nuevo estado IN_REVIEW, envío, programación y previsualización
-- ---------------------------------------------------------------------
alter table articles drop constraint if exists articles_status_check;
alter table articles
    add constraint articles_status_check
        check (status in ('DRAFT', 'IN_REVIEW', 'PUBLISHED', 'ARCHIVED'));

alter table articles
    add column submitted_at       timestamptz,
    add column scheduled_at       timestamptz,
    add column preview_token_hash varchar(64) unique,
    add column preview_created_at timestamptz;

comment on column articles.submitted_at is 'Última vez que el borrador se envió a revisión';
comment on column articles.scheduled_at is 'Fecha futura de publicación automática';
comment on column articles.preview_token_hash is 'SHA-256 del token del enlace de previsualización';

create index idx_articles_scheduled on articles (scheduled_at)
    where status = 'IN_REVIEW' and scheduled_at is not null;
create index idx_articles_in_review on articles (status, submitted_at desc nulls last);

-- ---------------------------------------------------------------------
-- Invitaciones para incorporar redactores
-- ---------------------------------------------------------------------
create table user_invitations (
    id            bigint generated always as identity primary key,
    email         varchar(254) not null,
    display_name  varchar(120) not null,
    token_hash    varchar(64)  not null unique,
    expires_at    timestamptz  not null,
    accepted_at   timestamptz,
    revoked_at    timestamptz,
    created_by    bigint       not null references users (id),
    created_at    timestamptz  not null default now()
);

comment on table user_invitations is 'Invitaciones para incorporar redactores (rol EDITOR)';

create index idx_user_invitations_email on user_invitations (lower(email));
create index idx_user_invitations_pending on user_invitations (created_at desc)
    where accepted_at is null and revoked_at is null;

-- ---------------------------------------------------------------------
-- Registro de auditoría de la redacción
-- ---------------------------------------------------------------------
create table audit_log (
    id          bigint generated always as identity primary key,
    actor_id    bigint references users (id) on delete set null,
    actor_name  varchar(120) not null,
    action      varchar(80)  not null,
    entity_type varchar(40)  not null,
    entity_id   bigint,
    summary     varchar(500) not null,
    created_at  timestamptz  not null default now()
);

comment on table audit_log is 'Registro de auditoría de acciones de la redacción';
comment on column audit_log.actor_name is 'Nombre del actor en el momento de la acción';
comment on column audit_log.actor_id is 'Perfil del actor; null si la acción la ejecutó el sistema';

create index idx_audit_log_created on audit_log (created_at desc, id desc);
create index idx_audit_log_entity on audit_log (entity_type, entity_id);
