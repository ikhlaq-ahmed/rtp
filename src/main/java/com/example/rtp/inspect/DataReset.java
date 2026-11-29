package com.example.rtp.inspect;

import com.example.rtp.shared.ScheduleControl;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Empties every business table and the batch history, for a clean local run from the workbench. The schema and
 * Flyway history stay. Scheduled jobs are paused while it runs so nothing writes in between. Only reachable when
 * rtp.ops.reset-enabled=true, which only the local profile sets.
 *
 * <p>Deletes in batches, one short transaction each: a single transaction over hundreds of thousands of rows was
 * slow and memory-hungry (found when a reset of a well-used local database ran for minutes). It is a wipe, so it
 * need not be atomic: an interrupted reset is finished by running it again.
 */
@Component
class DataReset {

    private static final Logger log = LoggerFactory.getLogger(DataReset.class);
    static final int BATCH = 5000;

    /** Table and the key to batch on, children before parents so foreign keys never block a delete. Null: all at once. */
    record Target(String table, String key) {
    }

    static final List<Target> TARGETS = List.of(
            new Target("payment_outcome", "id"), new Target("status_report_item", "sts_id"),
            new Target("outbound_pain014", "msg_id"), new Target("exception_case", "id"),
            new Target("status_history", "id"), new Target("file_reconciliation", "inbound_file_id"),
            new Target("outbox", "id"), new Target("outbox_archive", "id"), new Target("inbound_pain002", "msg_id"), new Target("rtp", "instr_id"),
            new Target("outbound_pmt_inf", "pmt_inf_id"), new Target("outbound_pain001", "msg_id"),
            new Target("inbound_document", "id"), new Target("file_fingerprint", "sha256"), new Target("inbound_file", "id"),
            new Target("BATCH_STEP_EXECUTION_CONTEXT", "STEP_EXECUTION_ID"), new Target("BATCH_STEP_EXECUTION", "STEP_EXECUTION_ID"),
            new Target("BATCH_JOB_EXECUTION_CONTEXT", "JOB_EXECUTION_ID"), new Target("BATCH_JOB_EXECUTION_PARAMS", null),
            new Target("BATCH_JOB_EXECUTION", "JOB_EXECUTION_ID"), new Target("BATCH_JOB_INSTANCE", "JOB_INSTANCE_ID"));

    static final List<String> TABLES = TARGETS.stream().map(Target::table).toList();

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final ScheduleControl schedules;
    private final com.example.rtp.observability.FinishedTally tally;

    DataReset(JdbcClient jdbc, TransactionTemplate tx, ScheduleControl schedules,
              com.example.rtp.observability.FinishedTally tally) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.schedules = schedules;
        this.tally = tally;
    }

    Map<String, Integer> reset() {
        List<String> paused = schedules.pauseAll();
        try {
            Map<String, Integer> deleted = new LinkedHashMap<>();
            for (Target t : TARGETS) {
                if (t.table().equals("inbound_file")) {
                    // A duplicate points at its original (same table): break those links so range batches can't trip.
                    tx.executeWithoutResult(s -> jdbc.sql(
                            "UPDATE inbound_file SET duplicate_of_file_id = NULL WHERE duplicate_of_file_id IS NOT NULL").update());
                }
                deleted.put(t.table(), t.key() == null ? deleteAll(t.table()) : deleteInBatches(t));
            }
            tally.reset();   // rtp_tally keeps its rows (they are configuration-like); only the counts go to zero
            log.warn("Data reset: {}", deleted);
            return deleted;
        } finally {
            schedules.resume(paused);
        }
    }

    private int deleteAll(String table) {
        Integer n = tx.execute(s -> jdbc.sql("DELETE FROM " + table).update());
        return n == null ? 0 : n;
    }

    /**
     * Range batches: find the key of the BATCH-th row, then delete everything up to it. Two index-friendly statements
     * per batch, portable between SQL Server and H2. (A "WHERE key IN (SELECT ... OFFSET/FETCH)" delete was
     * re-evaluated per row by H2 and stalled on 20,000 rows.)
     */
    private int deleteInBatches(Target t) {
        String boundary = "SELECT MAX(k) FROM (SELECT " + t.key() + " AS k FROM " + t.table() + " ORDER BY " + t.key()
                + " OFFSET 0 ROWS FETCH NEXT " + BATCH + " ROWS ONLY) b";
        String delete = "DELETE FROM " + t.table() + " WHERE " + t.key() + " <= :max";
        int total = 0;
        while (true) {
            List<Object> row = jdbc.sql(boundary).query((rs, i) -> rs.getObject(1)).list(); // MAX of nothing is NULL
            Object max = row.isEmpty() ? null : row.getFirst();
            if (max == null) {
                return total; // empty
            }
            Integer n = tx.execute(s -> jdbc.sql(delete).param("max", max).update());
            if (n == null || n == 0) {
                return total;
            }
            total += n;
        }
    }
}
