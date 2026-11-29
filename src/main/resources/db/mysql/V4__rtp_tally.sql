-- V4 (MySQL twin of db/migration V10).
-- Running totals of RTPs in a final status (StateGauges, FinishedTally), so metrics and the dashboard never count
-- the whole rtp table. Final statuses are never left, so the totals only grow: each refresh adds the status_history
-- rows written since the last one (above the "watermark" row). In-progress statuses are counted live instead.
CREATE TABLE rtp_tally (
    name  VARCHAR(40) NOT NULL PRIMARY KEY,
    tally BIGINT      NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- "watermark" is the last status_history id counted; the others count RTPs that reached each final status.
INSERT INTO rtp_tally (name, tally) VALUES
    ('watermark', 0), ('VALIDATION_FAILED', 0), ('RTP_REJECTED', 0), ('SETTLED', 0), ('PAYMENT_REJECTED', 0);
