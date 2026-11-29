-- V5 (PostgreSQL twin of db/migration V11): pausing an ingest. Set while someone has paused the ingest of this file (Control, Live or Database tab; POST /api/ops/ingest/{id}/pause).
-- The running Spring Batch job stops at its next chunk boundary and the poller leaves the file alone until it is
-- resumed; then the job restarts from its last committed chunk.
ALTER TABLE inbound_file ADD paused_at TIMESTAMP NULL;
