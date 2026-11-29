-- V1: initial schema. See docs/plan.md "Data model".
-- Dialect rule (ADR-0005): MSSQL syntax that H2 MODE=MSSQLServer also accepts.
-- Conventions: every DATETIME2 holds UTC; ISO identifiers are NVARCHAR(35); amounts DECIMAL(18,2).

CREATE TABLE inbound_file (
    id                   BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT pk_inbound_file PRIMARY KEY,
    file_name            NVARCHAR(255)  NOT NULL,
    sha256               CHAR(64)       NOT NULL,
    received_at          DATETIME2      NOT NULL,
    status               VARCHAR(32)    NOT NULL CONSTRAINT ck_inbound_file_status CHECK (status IN
                             ('RECEIVED', 'ACCEPTED', 'REJECTED_DUPLICATE', 'REJECTED_CONTROL_TOTALS', 'REJECTED_SCHEMA')),
    rejection_reason     NVARCHAR(1000) NULL,
    duplicate_of_file_id BIGINT         NULL CONSTRAINT fk_inbound_file_duplicate_of REFERENCES inbound_file (id)
);
CREATE INDEX ix_inbound_file_sha256 ON inbound_file (sha256);

-- One row per distinct file content; the dedupe gate. Duplicates are still recorded in inbound_file.
CREATE TABLE file_fingerprint (
    sha256          CHAR(64) NOT NULL CONSTRAINT pk_file_fingerprint PRIMARY KEY,
    inbound_file_id BIGINT   NOT NULL CONSTRAINT fk_file_fingerprint_file REFERENCES inbound_file (id)
);

-- One row per pain.013 Document (GrpHdr) inside an Inbound File.
CREATE TABLE inbound_document (
    id              BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT pk_inbound_document PRIMARY KEY,
    inbound_file_id   BIGINT        NOT NULL CONSTRAINT fk_inbound_document_file REFERENCES inbound_file (id),
    ordinal           INT           NOT NULL,
    msg_id            NVARCHAR(35)  NOT NULL,
    -- Who the MsgId is unique for: InitgPty BIC, else other id, else name (MsgId is unique per sender only).
    initg_pty_key     NVARCHAR(140) NOT NULL,
    cre_dt_tm         DATETIME2     NOT NULL,
    nb_of_txs         INT           NOT NULL,
    ctrl_sum          DECIMAL(18,5) NULL,
    -- Set only when the whole Document is rejected (group-level RJCT Status Report, Phase 7).
    group_status      VARCHAR(4)    NULL CONSTRAINT ck_inbound_document_group_status CHECK (group_status IN ('RJCT')),
    group_reason_code VARCHAR(4)    NULL,
    group_reason_text NVARCHAR(105) NULL,
    CONSTRAINT uq_inbound_document_sender_msg UNIQUE (initg_pty_key, msg_id),
    CONSTRAINT uq_inbound_document_ordinal UNIQUE (inbound_file_id, ordinal)
);

CREATE TABLE outbound_pain001 (
    msg_id     NVARCHAR(35)  NOT NULL CONSTRAINT pk_outbound_pain001 PRIMARY KEY,
    nb_of_txs  INT           NOT NULL,
    ctrl_sum   DECIMAL(18,2) NOT NULL,
    created_at DATETIME2     NOT NULL
);

CREATE TABLE outbound_pmt_inf (
    pmt_inf_id     NVARCHAR(35)  NOT NULL CONSTRAINT pk_outbound_pmt_inf PRIMARY KEY,
    pain001_msg_id NVARCHAR(35)  NOT NULL CONSTRAINT fk_outbound_pmt_inf_pain001 REFERENCES outbound_pain001 (msg_id),
    debtor_iban    VARCHAR(34)   NOT NULL,
    reqd_exctn_dt  DATE          NOT NULL,
    service_level  VARCHAR(4)    NULL,
    nb_of_txs      INT           NOT NULL,
    ctrl_sum       DECIMAL(18,2) NOT NULL
);
CREATE INDEX ix_outbound_pmt_inf_pain001 ON outbound_pmt_inf (pain001_msg_id);

-- One row per RTP. instr_id is ours and unique; end_to_end_id is the creditor's and is not.
-- orgnl_instr_id is the creditor's own optional InstrId, echoed as OrgnlInstrId in pain.014.
-- Business fields are nullable because a Validation Failure may have arrived without them.
CREATE TABLE rtp (
    instr_id             VARCHAR(35)   NOT NULL CONSTRAINT pk_rtp PRIMARY KEY,
    inbound_document_id  BIGINT        NOT NULL CONSTRAINT fk_rtp_document REFERENCES inbound_document (id),
    doc_seq              INT           NOT NULL,
    orgnl_pmt_inf_id     NVARCHAR(35)  NULL,
    orgnl_instr_id       NVARCHAR(35)  NULL,
    end_to_end_id        NVARCHAR(35)  NULL,
    amount               DECIMAL(18,5) NULL,
    currency             CHAR(3)       NULL,
    debtor_iban          VARCHAR(34)   NULL,
    debtor_name          NVARCHAR(140) NULL,
    creditor_iban        VARCHAR(34)   NULL,
    creditor_name        NVARCHAR(140) NULL,
    creditor_agent_bic   VARCHAR(11)   NULL,
    reqd_exctn_dt        DATE          NULL,
    xpry_dt_tm           DATETIME2     NULL,
    current_status       VARCHAR(32)   NOT NULL CONSTRAINT ck_rtp_current_status CHECK (current_status IN
                             ('RECEIVED', 'VALIDATION_FAILED', 'RTP_ACCEPTED', 'RTP_REJECTED', 'IN_PAIN001',
                              'PAYMENT_ACCEPTED_TECH', 'SETTLED', 'PAYMENT_REJECTED', 'TIMED_OUT')),
    last_reported_status VARCHAR(32)   NULL,
    timed_out_from       VARCHAR(32)   NULL CONSTRAINT ck_rtp_timed_out_from CHECK (timed_out_from IN
                             ('RTP_ACCEPTED', 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH')),
    status_reason_code   VARCHAR(4)    NULL,
    status_reason_text   NVARCHAR(105) NULL,
    status_deadline      DATETIME2     NULL,
    pain001_msg_id       NVARCHAR(35)  NULL CONSTRAINT fk_rtp_pain001 REFERENCES outbound_pain001 (msg_id),
    pmt_inf_id           NVARCHAR(35)  NULL CONSTRAINT fk_rtp_pmt_inf REFERENCES outbound_pmt_inf (pmt_inf_id),
    created_at           DATETIME2     NOT NULL,
    updated_at           DATETIME2     NOT NULL,
    version              INT           DEFAULT 0 NOT NULL,
    CONSTRAINT ck_rtp_timed_out_consistent CHECK (
        (current_status = 'TIMED_OUT' AND timed_out_from IS NOT NULL)
        OR (current_status <> 'TIMED_OUT' AND timed_out_from IS NULL)),
    -- Position in its Document; also stops a restarted ingest from inserting an RTP twice.
    CONSTRAINT uq_rtp_document_seq UNIQUE (inbound_document_id, doc_seq)
);
CREATE INDEX ix_rtp_status ON rtp (current_status);
CREATE INDEX ix_rtp_pmt_inf_e2e ON rtp (pmt_inf_id, end_to_end_id);
CREATE INDEX ix_rtp_deadline ON rtp (status_deadline);

CREATE TABLE inbound_pain002 (
    msg_id         NVARCHAR(35) NOT NULL CONSTRAINT pk_inbound_pain002 PRIMARY KEY,
    orgnl_msg_id   NVARCHAR(35) NOT NULL,
    received_at    DATETIME2    NOT NULL,
    result         VARCHAR(16)  NULL CONSTRAINT ck_inbound_pain002_result CHECK (result IN
                       ('APPLIED', 'SUPERSEDED', 'CONFLICT', 'UNMATCHED'))
);
CREATE INDEX ix_inbound_pain002_orgnl ON inbound_pain002 (orgnl_msg_id);

CREATE TABLE outbound_pain014 (
    msg_id              NVARCHAR(35) NOT NULL CONSTRAINT pk_outbound_pain014 PRIMARY KEY,
    inbound_document_id BIGINT       NOT NULL CONSTRAINT fk_outbound_pain014_document REFERENCES inbound_document (id),
    created_at          DATETIME2    NOT NULL
);

CREATE TABLE status_report_item (
    sts_id          NVARCHAR(35) NOT NULL CONSTRAINT pk_status_report_item PRIMARY KEY,
    pain014_msg_id  NVARCHAR(35) NOT NULL CONSTRAINT fk_status_report_item_pain014 REFERENCES outbound_pain014 (msg_id),
    instr_id        VARCHAR(35)  NOT NULL CONSTRAINT fk_status_report_item_rtp REFERENCES rtp (instr_id),
    reported_status VARCHAR(32)  NOT NULL,
    reason_code     VARCHAR(4)   NULL
);
CREATE INDEX ix_status_report_item_rtp ON status_report_item (instr_id);

CREATE TABLE status_history (
    id            BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT pk_status_history PRIMARY KEY,
    instr_id      VARCHAR(35)  NOT NULL CONSTRAINT fk_status_history_rtp REFERENCES rtp (instr_id),
    from_status   VARCHAR(32)  NULL,
    to_status     VARCHAR(32)  NOT NULL,
    source_msg_id NVARCHAR(35) NULL,
    changed_at    DATETIME2    NOT NULL
);
CREATE INDEX ix_status_history_rtp ON status_history (instr_id);

CREATE TABLE outbox (
    id              BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT pk_outbox PRIMARY KEY,
    destination     VARCHAR(200)   NOT NULL,
    message_type    VARCHAR(32)    NOT NULL,
    message_key     NVARCHAR(35)   NOT NULL,
    payload         NVARCHAR(MAX)  NOT NULL,
    headers         NVARCHAR(4000) NULL,
    created_at      DATETIME2      NOT NULL,
    published_at    DATETIME2      NULL,
    attempts        INT            DEFAULT 0 NOT NULL,
    next_attempt_at DATETIME2      NOT NULL,
    last_error      NVARCHAR(2000) NULL,
    CONSTRAINT uq_outbox_message UNIQUE (message_type, message_key)
);
CREATE INDEX ix_outbox_pending ON outbox (published_at, next_attempt_at);

CREATE TABLE exception_case (
    id              BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT pk_exception_case PRIMARY KEY,
    case_type       VARCHAR(32)    NOT NULL CONSTRAINT ck_exception_case_type CHECK (case_type IN
                        ('TIMED_OUT', 'CONFLICTING_OUTCOME', 'UNMATCHED_PAIN002', 'DUPLICATE_FILE', 'TERMINAL_ERROR')),
    instr_id        VARCHAR(35)    NULL CONSTRAINT fk_exception_case_rtp REFERENCES rtp (instr_id),
    inbound_file_id BIGINT         NULL CONSTRAINT fk_exception_case_file REFERENCES inbound_file (id),
    source_msg_id   NVARCHAR(35)   NULL,
    opened_at       DATETIME2      NOT NULL,
    closed_at       DATETIME2      NULL,
    detail          NVARCHAR(4000) NULL
);
CREATE INDEX ix_exception_case_open ON exception_case (case_type, closed_at);
