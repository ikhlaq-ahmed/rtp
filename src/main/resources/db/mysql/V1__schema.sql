-- MySQL 8 schema: the end state of db/migration V1 and V3-V8 (the SQL Server set), in one script.
-- Keep the two in step: a new migration there needs its PostgreSQL twin here (and in db/postgresql), with the same
-- version number. Flags are TINYINT 0/1 so the same SQL ("report_due = 1") runs on every database.
-- Every DATETIME(6) holds UTC. InnoDB, utf8mb4.

CREATE TABLE inbound_file (
    id                   BIGINT AUTO_INCREMENT PRIMARY KEY,
    file_name            VARCHAR(255)  NOT NULL,
    sha256               CHAR(64)      NOT NULL,
    received_at          DATETIME(6)     NOT NULL,
    status               VARCHAR(32)   NOT NULL CONSTRAINT ck_inbound_file_status CHECK (status IN
                             ('RECEIVED', 'ACCEPTED', 'REJECTED_DUPLICATE', 'REJECTED_CONTROL_TOTALS', 'REJECTED_SCHEMA')),
    rejection_reason     VARCHAR(1000) NULL,
    duplicate_of_file_id BIGINT        NULL,
    CONSTRAINT fk_inbound_file_duplicate_of FOREIGN KEY (duplicate_of_file_id) REFERENCES inbound_file (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_inbound_file_sha256 ON inbound_file (sha256);

CREATE TABLE file_fingerprint (
    sha256          CHAR(64) NOT NULL PRIMARY KEY,
    inbound_file_id BIGINT   NOT NULL,
    CONSTRAINT fk_file_fingerprint_file FOREIGN KEY (inbound_file_id) REFERENCES inbound_file (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE inbound_document (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    inbound_file_id   BIGINT        NOT NULL,
    ordinal           INT           NOT NULL,
    msg_id            VARCHAR(35)   NOT NULL,
    initg_pty_key     VARCHAR(140)  NOT NULL,
    cre_dt_tm         DATETIME(6)     NOT NULL,
    nb_of_txs         INT           NOT NULL,
    ctrl_sum          DECIMAL(18,5) NULL,
    group_status      VARCHAR(4)    NULL CONSTRAINT ck_inbound_document_group_status CHECK (group_status IN ('RJCT')),
    group_reason_code VARCHAR(4)    NULL,
    group_reason_text VARCHAR(105)  NULL,
    CONSTRAINT uq_inbound_document_sender_msg UNIQUE (initg_pty_key, msg_id),
    CONSTRAINT uq_inbound_document_ordinal UNIQUE (inbound_file_id, ordinal),
    CONSTRAINT fk_inbound_document_file FOREIGN KEY (inbound_file_id) REFERENCES inbound_file (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE outbound_pain001 (
    msg_id     VARCHAR(35)   NOT NULL PRIMARY KEY,
    nb_of_txs  INT           NOT NULL,
    ctrl_sum   DECIMAL(18,2) NOT NULL,
    created_at DATETIME(6)     NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE outbound_pmt_inf (
    pmt_inf_id     VARCHAR(35)   NOT NULL PRIMARY KEY,
    pain001_msg_id VARCHAR(35)   NOT NULL,
    debtor_iban    VARCHAR(34)   NOT NULL,
    reqd_exctn_dt  DATE          NOT NULL,
    service_level  VARCHAR(4)    NULL,
    nb_of_txs      INT           NOT NULL,
    ctrl_sum       DECIMAL(18,2) NOT NULL,
    CONSTRAINT fk_outbound_pmt_inf_pain001 FOREIGN KEY (pain001_msg_id) REFERENCES outbound_pain001 (msg_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_outbound_pmt_inf_pain001 ON outbound_pmt_inf (pain001_msg_id);

CREATE TABLE rtp (
    instr_id             VARCHAR(35)   NOT NULL PRIMARY KEY,
    inbound_document_id  BIGINT        NOT NULL,
    doc_seq              INT           NOT NULL,
    orgnl_pmt_inf_id     VARCHAR(35)   NULL,
    orgnl_instr_id       VARCHAR(35)   NULL,
    end_to_end_id        VARCHAR(35)   NULL,
    amount               DECIMAL(18,5) NULL,
    currency             CHAR(3)       NULL,
    debtor_iban          VARCHAR(34)   NULL,
    debtor_name          VARCHAR(140)  NULL,
    creditor_iban        VARCHAR(34)   NULL,
    creditor_name        VARCHAR(140)  NULL,
    creditor_agent_bic   VARCHAR(11)   NULL,
    reqd_exctn_dt        DATE          NULL,
    xpry_dt_tm           DATETIME(6)     NULL,
    current_status       VARCHAR(32)   NOT NULL CONSTRAINT ck_rtp_current_status CHECK (current_status IN
                             ('RECEIVED', 'VALIDATION_FAILED', 'RTP_ACCEPTED', 'RTP_REJECTED', 'IN_PAIN001',
                              'PAYMENT_ACCEPTED_TECH', 'SETTLED', 'PAYMENT_REJECTED', 'TIMED_OUT')),
    last_reported_status VARCHAR(32)   NULL,
    timed_out_from       VARCHAR(32)   NULL CONSTRAINT ck_rtp_timed_out_from CHECK (timed_out_from IN
                             ('RTP_ACCEPTED', 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH')),
    status_reason_code   VARCHAR(4)    NULL,
    status_reason_text   VARCHAR(105)  NULL,
    status_deadline      DATETIME(6)     NULL,
    pain001_msg_id       VARCHAR(35)   NULL,
    pmt_inf_id           VARCHAR(35)   NULL,
    created_at           DATETIME(6)     NOT NULL,
    updated_at           DATETIME(6)     NOT NULL,
    version              INT           DEFAULT 0 NOT NULL,
    exctn_dt             DATE          NULL,
    service_level        VARCHAR(35)   NULL,
    local_instrument     VARCHAR(35)   NULL,
    rmt_inf_ustrd        VARCHAR(140)  NULL,
    rmt_inf_cdtr_ref     VARCHAR(35)   NULL,
    report_due           TINYINT      DEFAULT 0 NOT NULL,
    payment_hold         VARCHAR(400)  NULL,
    CONSTRAINT ck_rtp_timed_out_consistent CHECK (
        (current_status = 'TIMED_OUT' AND timed_out_from IS NOT NULL)
        OR (current_status <> 'TIMED_OUT' AND timed_out_from IS NULL)),
    CONSTRAINT uq_rtp_document_seq UNIQUE (inbound_document_id, doc_seq),
    CONSTRAINT fk_rtp_document FOREIGN KEY (inbound_document_id) REFERENCES inbound_document (id),
    CONSTRAINT fk_rtp_pain001 FOREIGN KEY (pain001_msg_id) REFERENCES outbound_pain001 (msg_id),
    CONSTRAINT fk_rtp_pmt_inf FOREIGN KEY (pmt_inf_id) REFERENCES outbound_pmt_inf (pmt_inf_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_rtp_status ON rtp (current_status);
CREATE INDEX ix_rtp_pmt_inf_e2e ON rtp (pmt_inf_id, end_to_end_id);
CREATE INDEX ix_rtp_deadline ON rtp (status_deadline);
CREATE INDEX ix_rtp_duplicate_check ON rtp (creditor_iban, end_to_end_id, amount);
CREATE INDEX ix_rtp_pain001 ON rtp (pain001_msg_id);
CREATE INDEX ix_rtp_status_deadline ON rtp (current_status, status_deadline);
CREATE INDEX ix_rtp_report_due ON rtp (report_due, inbound_document_id);

CREATE TABLE inbound_pain002 (
    msg_id       VARCHAR(35) NOT NULL PRIMARY KEY,
    orgnl_msg_id VARCHAR(35) NOT NULL,
    received_at  DATETIME(6)   NOT NULL,
    result       VARCHAR(16) NULL CONSTRAINT ck_inbound_pain002_result CHECK (result IN
                     ('APPLIED', 'SUPERSEDED', 'CONFLICT', 'UNMATCHED', 'NO_CHANGE', 'FAILED')),
    payload      LONGTEXT        NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_inbound_pain002_orgnl ON inbound_pain002 (orgnl_msg_id);

CREATE TABLE outbound_pain014 (
    msg_id              VARCHAR(35) NOT NULL PRIMARY KEY,
    inbound_document_id BIGINT      NOT NULL,
    created_at          DATETIME(6)   NOT NULL,
    group_status        VARCHAR(4)  NULL,
    nb_of_items         INT         NULL,
    CONSTRAINT fk_outbound_pain014_document FOREIGN KEY (inbound_document_id) REFERENCES inbound_document (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_outbound_pain014_document ON outbound_pain014 (inbound_document_id);

CREATE TABLE status_report_item (
    sts_id          VARCHAR(35)  NOT NULL PRIMARY KEY,
    pain014_msg_id  VARCHAR(35)  NOT NULL,
    instr_id        VARCHAR(35)  NOT NULL,
    reported_status VARCHAR(32)  NOT NULL,
    reason_code     VARCHAR(4)   NULL,
    reported_code   VARCHAR(4)   NULL,
    reason_text     VARCHAR(105) NULL,
    CONSTRAINT fk_status_report_item_pain014 FOREIGN KEY (pain014_msg_id) REFERENCES outbound_pain014 (msg_id),
    CONSTRAINT fk_status_report_item_rtp FOREIGN KEY (instr_id) REFERENCES rtp (instr_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_status_report_item_rtp ON status_report_item (instr_id);

CREATE TABLE status_history (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    instr_id      VARCHAR(35) NOT NULL,
    from_status   VARCHAR(32) NULL,
    to_status     VARCHAR(32) NOT NULL,
    source_msg_id VARCHAR(35) NULL,
    changed_at    DATETIME(6)   NOT NULL,
    CONSTRAINT fk_status_history_rtp FOREIGN KEY (instr_id) REFERENCES rtp (instr_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_status_history_rtp ON status_history (instr_id);

CREATE TABLE outbox (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    destination     VARCHAR(200)  NOT NULL,
    message_type    VARCHAR(32)   NOT NULL,
    message_key     VARCHAR(35)   NOT NULL,
    payload         LONGTEXT          NOT NULL,
    headers         VARCHAR(4000) NULL,
    created_at      DATETIME(6)     NOT NULL,
    published_at    DATETIME(6)     NULL,
    attempts        INT           DEFAULT 0 NOT NULL,
    next_attempt_at DATETIME(6)     NOT NULL,
    last_error      VARCHAR(2000) NULL,
    failed_at       DATETIME(6)     NULL,
    CONSTRAINT uq_outbox_message UNIQUE (message_type, message_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_outbox_pending ON outbox (published_at, next_attempt_at);

CREATE TABLE exception_case (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    case_type       VARCHAR(32)   NOT NULL CONSTRAINT ck_exception_case_type CHECK (case_type IN
                        ('TIMED_OUT', 'CONFLICTING_OUTCOME', 'UNMATCHED_PAIN002', 'DUPLICATE_FILE', 'TERMINAL_ERROR',
                         'RECONCILIATION_BREAK')),
    instr_id        VARCHAR(35)   NULL,
    inbound_file_id BIGINT        NULL,
    source_msg_id   VARCHAR(35)   NULL,
    opened_at       DATETIME(6)     NOT NULL,
    closed_at       DATETIME(6)     NULL,
    detail          VARCHAR(4000) NULL,
    resolution      VARCHAR(1000) NULL,
    CONSTRAINT fk_exception_case_rtp FOREIGN KEY (instr_id) REFERENCES rtp (instr_id),
    CONSTRAINT fk_exception_case_file FOREIGN KEY (inbound_file_id) REFERENCES inbound_file (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_exception_case_open ON exception_case (case_type, closed_at);
CREATE INDEX ix_exception_case_rtp ON exception_case (instr_id);
CREATE INDEX ix_exception_case_file ON exception_case (inbound_file_id);

CREATE TABLE payment_outcome (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    pain002_msg_id      VARCHAR(35)  NOT NULL,
    instr_id            VARCHAR(35)  NULL,
    status_level        VARCHAR(8)   NOT NULL CONSTRAINT ck_payment_outcome_level CHECK (status_level IN
                            ('GROUP', 'PMT_INF', 'TX')),
    orgnl_pmt_inf_id    VARCHAR(35)  NULL,
    orgnl_instr_id      VARCHAR(35)  NULL,
    orgnl_end_to_end_id VARCHAR(35)  NULL,
    sts_id              VARCHAR(35)  NULL,
    status_code         VARCHAR(4)   NULL,
    reason_code         VARCHAR(4)   NULL,
    reason_text         VARCHAR(105) NULL,
    result              VARCHAR(16)  NOT NULL CONSTRAINT ck_payment_outcome_result CHECK (result IN
                            ('APPLIED', 'SUPERSEDED', 'CONFLICT', 'UNMATCHED', 'NO_CHANGE')),
    CONSTRAINT fk_payment_outcome_pain002 FOREIGN KEY (pain002_msg_id) REFERENCES inbound_pain002 (msg_id),
    CONSTRAINT fk_payment_outcome_rtp FOREIGN KEY (instr_id) REFERENCES rtp (instr_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX ix_payment_outcome_pain002 ON payment_outcome (pain002_msg_id);
CREATE INDEX ix_payment_outcome_rtp ON payment_outcome (instr_id);

CREATE TABLE file_reconciliation (
    inbound_file_id          BIGINT        NOT NULL PRIMARY KEY
,
    computed_at              DATETIME(6)     NOT NULL,
    received                 INT           NOT NULL,
    declared_amount          DECIMAL(18,5) NULL,
    validation_failed_count  INT           NOT NULL,
    validation_failed_amount DECIMAL(18,5) NOT NULL,
    rtp_rejected_count       INT           NOT NULL,
    rtp_rejected_amount      DECIMAL(18,5) NOT NULL,
    settled_count            INT           NOT NULL,
    settled_amount           DECIMAL(18,5) NOT NULL,
    payment_rejected_count   INT           NOT NULL,
    payment_rejected_amount  DECIMAL(18,5) NOT NULL,
    pending_count            INT           NOT NULL,
    pending_amount           DECIMAL(18,5) NOT NULL,
    count_check              VARCHAR(16)   NOT NULL,
    amount_check             VARCHAR(16)   NOT NULL,
    complete                 TINYINT      NOT NULL,
    CONSTRAINT fk_file_reconciliation_file FOREIGN KEY (inbound_file_id) REFERENCES inbound_file (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
