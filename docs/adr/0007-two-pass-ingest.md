# Inbound Files are read twice: a read-only precheck, then a chunked load

Rule 4 says a file whose NbOfTxs or CtrlSum doesn't match is rejected whole. Spring Batch commits every 500 RTPs, so finding the mismatch only at the end of a single pass would mean undoing chunks that are already committed. Instead, a first streaming pass (`Pain013Precheck`, which writes nothing to the database) validates each Document against the XSD, counts its transactions and sums its amounts. Only a clean file reaches the second pass (`Pain013Reader` in the batch job), which loads the RTPs. The cost is reading the file twice. Both passes stream, so memory stays at about one transaction whatever the file size.

The precheck also pins each XSD error to the transaction it occurred in. An error inside one CdtTrfTx makes only that RTP a Validation Failure (reason FF01). An error anywhere else (GrpHdr, the PmtInf header, malformed XML, a DOCTYPE) rejects the whole file as REJECTED_SCHEMA.

**Crash recovery (found with the workbench's crash drills).**
- **Claiming:** the poller claims each file by moving it into `archive/PROCESSING` before ingesting it, and archives it from there by outcome. A file still in PROCESSING at startup is the service's own unfinished work, never a creditor resend. It is resumed, or archived as it is if its ingest had already finished, so it never becomes a duplicate of itself.
- **Abandoned runs:** a hard kill leaves the Spring Batch execution marked STARTED, and Batch will not restart a "running" job. Before resuming, the ingest calls `JobOperator.recover` on such an execution, then restarts from the last committed chunk. This is safe because `IngestRuns` guarantees no other ingest of that file runs in this JVM, and the poller is single-instance.
- **Coverage:** `IngestKillRecoveryTest`, and `tools/workbench/scripts/crash-drill.mjs`.
