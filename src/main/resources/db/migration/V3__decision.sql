-- V3: Decision step (Phase 3).
-- exctn_dt is the execution date we will actually use: ReqdExctnDt, or today when a past date
-- arrived before the same-day cut-off. Set only for accepted RTPs.
ALTER TABLE rtp ADD exctn_dt DATE NULL;

-- Supports the "duplicate active RTP" rule: same creditor account, EndToEndId and amount.
CREATE INDEX ix_rtp_duplicate_check ON rtp (creditor_iban, end_to_end_id, amount);
