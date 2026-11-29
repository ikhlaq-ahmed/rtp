-- V5: Payment Outcomes from pain.002 (Phase 5).

-- The message as received, for investigation and replay.
ALTER TABLE inbound_pain002 ADD payload NVARCHAR(MAX) NULL;

-- Message-level result, the most attention-worthy of its items:
-- UNMATCHED > CONFLICT > APPLIED > SUPERSEDED > NO_CHANGE. FAILED: it could not be applied at all
-- (an exception case says why). NULL only while the message is being applied.
ALTER TABLE inbound_pain002 DROP CONSTRAINT ck_inbound_pain002_result;
ALTER TABLE inbound_pain002 ADD CONSTRAINT ck_inbound_pain002_result CHECK (result IN
    ('APPLIED', 'SUPERSEDED', 'CONFLICT', 'UNMATCHED', 'NO_CHANGE', 'FAILED'));

-- One row per Payment a pain.002 spoke about (after inheritance), plus one per entry that matched nothing.
CREATE TABLE payment_outcome (
    id                  BIGINT IDENTITY(1,1) NOT NULL CONSTRAINT pk_payment_outcome PRIMARY KEY,
    pain002_msg_id      NVARCHAR(35)  NOT NULL CONSTRAINT fk_payment_outcome_pain002 REFERENCES inbound_pain002 (msg_id),
    instr_id            VARCHAR(35)   NULL CONSTRAINT fk_payment_outcome_rtp REFERENCES rtp (instr_id),
    status_level        VARCHAR(8)    NOT NULL CONSTRAINT ck_payment_outcome_level CHECK (status_level IN
                            ('GROUP', 'PMT_INF', 'TX')),
    orgnl_pmt_inf_id    NVARCHAR(35)  NULL,
    orgnl_instr_id      NVARCHAR(35)  NULL,
    orgnl_end_to_end_id NVARCHAR(35)  NULL,
    sts_id              NVARCHAR(35)  NULL,
    status_code         VARCHAR(4)    NULL,
    reason_code         VARCHAR(4)    NULL,
    reason_text         NVARCHAR(105) NULL,
    result              VARCHAR(16)   NOT NULL CONSTRAINT ck_payment_outcome_result CHECK (result IN
                            ('APPLIED', 'SUPERSEDED', 'CONFLICT', 'UNMATCHED', 'NO_CHANGE'))
);
CREATE INDEX ix_payment_outcome_pain002 ON payment_outcome (pain002_msg_id);
CREATE INDEX ix_payment_outcome_rtp ON payment_outcome (instr_id);

-- Matching a pain.002 loads the Payments of one pain.001.
CREATE INDEX ix_rtp_pain001 ON rtp (pain001_msg_id);
