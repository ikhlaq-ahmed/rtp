-- V7: the delta reporter (Phase 7, ADR-0001).

-- Set by StatusChanger on every status change, cleared by the reporter once the RTP's reportable status has
-- been sent (or turned out unchanged). The reporter reads only flagged rows instead of scanning every RTP.
ALTER TABLE rtp ADD report_due BIT DEFAULT 0 NOT NULL;
CREATE INDEX ix_rtp_report_due ON rtp (report_due, inbound_document_id);

-- RJCT for a group-level report (a Document rejected as a whole); NULL for a transaction-level one.
ALTER TABLE outbound_pain014 ADD group_status VARCHAR(4) NULL;
ALTER TABLE outbound_pain014 ADD nb_of_items INT NULL;
CREATE INDEX ix_outbound_pain014_document ON outbound_pain014 (inbound_document_id);

-- The ISO code actually sent and the reason text, next to the lifecycle status it stood for.
ALTER TABLE status_report_item ADD reported_code VARCHAR(4) NULL;
ALTER TABLE status_report_item ADD reason_text NVARCHAR(105) NULL;
