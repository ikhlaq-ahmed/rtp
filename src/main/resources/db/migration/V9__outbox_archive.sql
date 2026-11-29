-- V9: outbox housekeeping. Published outbox rows older than rtp.housekeeping.outbox-retention are moved here by
-- OutboxHousekeeping, so the outbox stays small while a copy of every sent message is kept. How long this table
-- keeps rows is a compliance decision still to be made; nothing deletes from it yet.
CREATE TABLE outbox_archive (
    id              BIGINT         NOT NULL CONSTRAINT pk_outbox_archive PRIMARY KEY,
    destination     VARCHAR(200)   NOT NULL,
    message_type    VARCHAR(32)    NOT NULL,
    message_key     NVARCHAR(35)   NOT NULL,
    payload         NVARCHAR(MAX)  NOT NULL,
    headers         NVARCHAR(4000) NULL,
    created_at      DATETIME2      NOT NULL,
    published_at    DATETIME2      NOT NULL,
    attempts        INT            NOT NULL,
    archived_at     DATETIME2      NOT NULL
);
CREATE INDEX ix_outbox_archive_message ON outbox_archive (message_type, message_key);
CREATE INDEX ix_outbox_archive_published ON outbox_archive (published_at);
-- Housekeeping selects published rows by age through ix_outbox_pending (published_at, next_attempt_at).
-- Every outbound message, live or archived, for reading (inspection API). Never write through it.
CREATE VIEW outbox_all AS
    SELECT id, destination, message_type, message_key, payload, headers, created_at, published_at, attempts,
           next_attempt_at, failed_at, last_error, CAST(NULL AS DATETIME2) AS archived_at
    FROM outbox
    UNION ALL
    SELECT id, destination, message_type, message_key, payload, headers, created_at, published_at, attempts,
           published_at, NULL, NULL, archived_at
    FROM outbox_archive;
