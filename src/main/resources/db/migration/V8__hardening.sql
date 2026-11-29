-- V8: hardening (Phase 8).

-- Set when an accepted RTP can't be written into a schema-valid pain.001 (e.g. a creditor agent BIC that the
-- pain.013 XSD allows but pain.001.001.03 doesn't). The builder skips it so it no longer blocks every other
-- Payment; a TERMINAL_ERROR case says why. Clearing the column puts the RTP back into planning.
ALTER TABLE rtp ADD payment_hold NVARCHAR(400) NULL;
