-- V4: pain.001 builder and outbox publisher (Phase 4).

-- Carried from pain.013 into pain.001. Service level and local instrument (e.g. INST) are part of the
-- PmtInf grouping key; remittance info lets the creditor reconcile the incoming payment.
ALTER TABLE rtp ADD service_level VARCHAR(35) NULL;
ALTER TABLE rtp ADD local_instrument VARCHAR(35) NULL;
ALTER TABLE rtp ADD rmt_inf_ustrd NVARCHAR(140) NULL;
ALTER TABLE rtp ADD rmt_inf_cdtr_ref NVARCHAR(35) NULL;

-- Set when the publisher gave up after the last retry; an exception case is opened at the same time.
ALTER TABLE outbox ADD failed_at DATETIME2 NULL;
