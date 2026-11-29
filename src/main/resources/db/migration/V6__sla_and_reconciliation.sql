-- V6: SLA sweeper, reconciliation and the exception case API (Phase 6).

-- How a case was closed: automatically (a late Payment Outcome, a reconciliation that balances again) or by hand.
ALTER TABLE exception_case ADD resolution NVARCHAR(1000) NULL;
ALTER TABLE exception_case DROP CONSTRAINT ck_exception_case_type;
ALTER TABLE exception_case ADD CONSTRAINT ck_exception_case_type CHECK (case_type IN
    ('TIMED_OUT', 'CONFLICTING_OUTCOME', 'UNMATCHED_PAIN002', 'DUPLICATE_FILE', 'TERMINAL_ERROR',
     'RECONCILIATION_BREAK'));
CREATE INDEX ix_exception_case_rtp ON exception_case (instr_id);
CREATE INDEX ix_exception_case_file ON exception_case (inbound_file_id);

-- The sweeper selects on (current_status, status_deadline).
CREATE INDEX ix_rtp_status_deadline ON rtp (current_status, status_deadline);

-- The last reconciliation of each accepted Inbound File. The REST API computes live; this snapshot is what
-- the scheduled job saw, and complete = 1 takes the file off the job's list.
CREATE TABLE file_reconciliation (
    inbound_file_id          BIGINT        NOT NULL CONSTRAINT pk_file_reconciliation PRIMARY KEY
                                 CONSTRAINT fk_file_reconciliation_file REFERENCES inbound_file (id),
    computed_at              DATETIME2     NOT NULL,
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
    complete                 BIT           NOT NULL
);
