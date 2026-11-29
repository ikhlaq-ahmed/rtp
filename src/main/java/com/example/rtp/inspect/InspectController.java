package com.example.rtp.inspect;

import com.example.rtp.reconciliation.ReconciliationService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only view of everything the service did, step by step: files, Documents, RTPs with their status
 * history, the pain.001 / pain.002 / pain.014 messages and their payloads. Built for the workbench in
 * tools/workbench and for support. It exposes payment data, so it is off unless rtp.inspect.enabled=true;
 * put it behind authentication before enabling it anywhere real.
 */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "rtp.inspect.enabled", havingValue = "true")
class InspectController {

    static final int MAX_LIMIT = 1000;
    private static final Set<String> OUTBOUND_TYPES = Set.of("PAIN001", "PAIN014");

    private final InspectStore store;
    private final ReconciliationService reconciliation;
    private final com.example.rtp.observability.StateGauges gauges;

    InspectController(InspectStore store, ReconciliationService reconciliation, com.example.rtp.observability.StateGauges gauges) {
        this.store = store;
        this.gauges = gauges;
        this.reconciliation = reconciliation;
    }

    /**
     * One call for the live dashboard: counts at every step of the flow. RTP counts come from the state gauges
     * (live counts for in-progress statuses, running totals for final ones), never from counting the rtp table.
     */
    @GetMapping("/overview")
    Map<String, Object> overview() {
        gauges.refresh();
        Map<String, Object> g = gauges.snapshot();
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("rtpsByStatus", g.get("rtpsByStatus"));
        o.put("filesByStatus", store.countBy("SELECT status, COUNT(*) FROM inbound_file GROUP BY status"));
        o.put("pain002ByResult", store.countBy(
                "SELECT COALESCE(result, 'IN_PROGRESS'), COUNT(*) FROM inbound_pain002 GROUP BY result"));
        o.put("openExceptionsByType", g.get("openExceptionsByType"));
        o.put("outbox", Map.of(
                "pending", g.get("outboxPending"),
                "failed", g.get("outboxFailed"),
                "published", store.count("SELECT COUNT(*) FROM outbox WHERE published_at IS NOT NULL"),
                "archived", store.count("SELECT COUNT(*) FROM outbox_archive")));
        o.put("pain001Files", store.count("SELECT COUNT(*) FROM outbound_pain001"));
        o.put("statusReports", store.count("SELECT COUNT(*) FROM outbound_pain014"));
        o.put("reportsDue", g.get("reportsDue"));
        o.put("paymentsHeld", g.get("paymentsHeld"));
        o.put("filesReconciled", store.count("SELECT COUNT(*) FROM file_reconciliation WHERE complete = 1"));
        o.put("filesUnbalanced", store.count(
                "SELECT COUNT(*) FROM file_reconciliation WHERE count_check = 'UNBALANCED' OR amount_check = 'UNBALANCED'"));
        o.put("statusChanges", store.count("SELECT COUNT(*) FROM status_history"));
        return o;
    }

    @GetMapping("/files")
    List<Map<String, Object>> files(@RequestParam(defaultValue = "50") int limit) {
        return store.rows("""
                SELECT f.id, f.file_name, f.status, f.received_at, f.rejection_reason, f.duplicate_of_file_id,
                       (SELECT COUNT(*) FROM inbound_document d WHERE d.inbound_file_id = f.id) AS documents,
                       (SELECT COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = f.id) AS rtps,
                       (SELECT complete FROM file_reconciliation fr WHERE fr.inbound_file_id = f.id) AS reconciled,
                       CASE WHEN f.paused_at IS NOT NULL THEN 1 ELSE 0 END AS paused,
                       (SELECT COUNT(*) FROM BATCH_JOB_EXECUTION_PARAMS p
                        WHERE p.PARAMETER_NAME = 'fileId' AND p.PARAMETER_VALUE = CAST(f.id AS VARCHAR(20))) AS ingest_runs
                FROM inbound_file f ORDER BY f.id DESC OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""",
                Map.of("limit", limit(limit)));
    }

    @GetMapping("/files/{id}")
    Map<String, Object> file(@PathVariable long id) {
        Map<String, Object> f = new LinkedHashMap<>(store.row(
                "SELECT id, file_name, sha256, status, received_at, rejection_reason, duplicate_of_file_id FROM inbound_file WHERE id = :id",
                Map.of("id", id)).orElseThrow(() -> notFound("file " + id)));
        f.put("documents", store.rows("""
                SELECT id, ordinal, msg_id, initg_pty_key, cre_dt_tm, nb_of_txs, ctrl_sum,
                       group_status, group_reason_code, group_reason_text
                FROM inbound_document WHERE inbound_file_id = :id ORDER BY ordinal""", Map.of("id", id)));
        f.put("rtpsByStatus", store.countBy("""
                SELECT r.current_status, COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = %d GROUP BY r.current_status""".formatted(id)));
        // Joins rather than IN (subquery) / OR: those degrade to nested scans once the rtp table is large.
        f.put("pain001s", store.rows("""
                SELECT p.msg_id, p.nb_of_txs, p.ctrl_sum, p.created_at, o.published_at, o.attempts, o.failed_at
                FROM (SELECT DISTINCT r.pain001_msg_id AS msg_id FROM inbound_document d
                      JOIN rtp r ON r.inbound_document_id = d.id
                      WHERE d.inbound_file_id = :id AND r.pain001_msg_id IS NOT NULL) used
                JOIN outbound_pain001 p ON p.msg_id = used.msg_id
                LEFT JOIN outbox_all o ON o.message_type = 'PAIN001' AND o.message_key = p.msg_id
                ORDER BY p.created_at""", Map.of("id", id)));
        f.put("statusReports", store.rows("""
                SELECT p.msg_id, p.created_at, p.group_status, p.nb_of_items, d.msg_id AS document_msg_id,
                       o.published_at
                FROM outbound_pain014 p JOIN inbound_document d ON d.id = p.inbound_document_id
                LEFT JOIN outbox_all o ON o.message_type = 'PAIN014' AND o.message_key = p.msg_id
                WHERE d.inbound_file_id = :id ORDER BY p.created_at, p.msg_id""", Map.of("id", id)));
        f.put("exceptions", store.rows("""
                SELECT id, case_type, instr_id, source_msg_id, opened_at, closed_at, detail, resolution
                FROM exception_case WHERE inbound_file_id = :id
                UNION ALL
                SELECT e.id, e.case_type, e.instr_id, e.source_msg_id, e.opened_at, e.closed_at, e.detail, e.resolution
                FROM inbound_document d
                JOIN rtp r ON r.inbound_document_id = d.id
                JOIN exception_case e ON e.instr_id = r.instr_id
                WHERE d.inbound_file_id = :id
                ORDER BY id""", Map.of("id", id)));
        f.put("reconciliation", reconciliation.reconcile(id).orElse(null));
        // Every batch run that loaded this file. More than one means it was interrupted and resumed (ADR-0007);
        // Spring Batch keeps these times in the service's local time zone, so they go out as plain text.
        f.put("ingestRuns", store.rows("""
                SELECT e.JOB_EXECUTION_ID AS execution_id, e.STATUS AS status, e.EXIT_CODE AS exit_code,
                       CAST(e.START_TIME AS VARCHAR(30)) AS started_local, CAST(e.END_TIME AS VARCHAR(30)) AS ended_local,
                       s.READ_COUNT AS read_count, s.WRITE_COUNT AS write_count, s.COMMIT_COUNT AS commit_count,
                       s.ROLLBACK_COUNT AS rollback_count
                FROM BATCH_JOB_EXECUTION e
                JOIN BATCH_JOB_EXECUTION_PARAMS p ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID AND p.PARAMETER_NAME = 'fileId'
                LEFT JOIN BATCH_STEP_EXECUTION s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
                WHERE p.PARAMETER_VALUE = :fid
                ORDER BY e.JOB_EXECUTION_ID""", Map.of("fid", String.valueOf(id))));
        return f;
    }

    /**
     * Where one file is in the flow, cheap enough to poll every second: status counts, pain.001 sent, pain.002
     * received, Status Reports written, and the loading step's chunk counters while it runs.
     */
    @GetMapping("/files/{id}/progress")
    Map<String, Object> progress(@PathVariable long id) {
        Map<String, Object> p = new LinkedHashMap<>(store.row(
                "SELECT id, file_name, status, received_at, CASE WHEN paused_at IS NOT NULL THEN 1 ELSE 0 END AS paused FROM inbound_file WHERE id = :id", Map.of("id", id))
                .orElseThrow(() -> notFound("file " + id)));
        p.put("declared", store.count("SELECT COALESCE(SUM(nb_of_txs), 0) FROM inbound_document WHERE inbound_file_id = " + id));
        p.put("rtpsByStatus", store.countBy("""
                SELECT r.current_status, COUNT(*) FROM inbound_document d JOIN rtp r ON r.inbound_document_id = d.id
                WHERE d.inbound_file_id = %d GROUP BY r.current_status""".formatted(id)));
        p.put("reported", store.countBy("""
                SELECT r.last_reported_status, COUNT(*) FROM inbound_document d JOIN rtp r ON r.inbound_document_id = d.id
                WHERE d.inbound_file_id = %d AND r.last_reported_status IS NOT NULL GROUP BY r.last_reported_status""".formatted(id)));
        p.put("pain001", store.row("""
                SELECT COUNT(*) AS files, COALESCE(SUM(CASE WHEN o.published_at IS NOT NULL THEN 1 ELSE 0 END), 0) AS sent
                FROM (SELECT DISTINCT r.pain001_msg_id AS msg_id FROM inbound_document d JOIN rtp r ON r.inbound_document_id = d.id
                      WHERE d.inbound_file_id = :id AND r.pain001_msg_id IS NOT NULL) used
                LEFT JOIN outbox_all o ON o.message_type = 'PAIN001' AND o.message_key = used.msg_id""", Map.of("id", id)).orElse(Map.of()));
        p.put("pain002", store.count("""
                SELECT COUNT(*) FROM inbound_pain002 i WHERE i.orgnl_msg_id IN (
                  SELECT DISTINCT r.pain001_msg_id FROM inbound_document d JOIN rtp r ON r.inbound_document_id = d.id
                  WHERE d.inbound_file_id = %d AND r.pain001_msg_id IS NOT NULL)""".formatted(id)));
        p.put("statusReports", store.count(
                "SELECT COUNT(*) FROM outbound_pain014 p JOIN inbound_document d ON d.id = p.inbound_document_id WHERE d.inbound_file_id = " + id));
        p.put("loading", store.row("""
                SELECT e.STATUS AS status, s.READ_COUNT AS read_count, s.WRITE_COUNT AS write_count, s.COMMIT_COUNT AS commit_count
                FROM BATCH_JOB_EXECUTION e
                JOIN BATCH_JOB_EXECUTION_PARAMS bp ON bp.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID AND bp.PARAMETER_NAME = 'fileId'
                LEFT JOIN BATCH_STEP_EXECUTION s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
                WHERE bp.PARAMETER_VALUE = :fid ORDER BY e.JOB_EXECUTION_ID DESC OFFSET 0 ROWS FETCH NEXT 1 ROWS ONLY""",
                Map.of("fid", String.valueOf(id))).orElse(null));
        p.put("reconciled", store.row("SELECT complete, count_check, amount_check FROM file_reconciliation WHERE inbound_file_id = :id",
                Map.of("id", id)).orElse(null));
        return p;
    }

    /**
     * Every accepted file with its last saved reconciliation (what the scheduled job or a manual run saw), newest
     * first. state: open (not complete), complete, unbalanced, or empty for all.
     */
    @GetMapping("/reconciliations")
    List<Map<String, Object>> reconciliations(@RequestParam(defaultValue = "") String state,
                                              @RequestParam(defaultValue = "50") int limit) {
        return store.rows("""
                SELECT f.id AS file_id, f.file_name, f.received_at,
                       (SELECT COALESCE(SUM(d.nb_of_txs), 0) FROM inbound_document d WHERE d.inbound_file_id = f.id) AS declared_count,
                       r.computed_at, r.received, r.declared_amount,
                       r.validation_failed_count, r.validation_failed_amount, r.rtp_rejected_count, r.rtp_rejected_amount,
                       r.settled_count, r.settled_amount, r.payment_rejected_count, r.payment_rejected_amount,
                       r.pending_count, r.pending_amount, r.count_check, r.amount_check, r.complete,
                       (SELECT COUNT(*) FROM exception_case c WHERE c.inbound_file_id = f.id
                          AND c.case_type = 'RECONCILIATION_BREAK' AND c.closed_at IS NULL) AS open_breaks
                FROM inbound_file f LEFT JOIN file_reconciliation r ON r.inbound_file_id = f.id
                WHERE f.status = 'ACCEPTED'
                  AND (:state = ''
                       OR (:state = 'open' AND (r.complete IS NULL OR r.complete = 0))
                       OR (:state = 'complete' AND r.complete = 1)
                       OR (:state = 'unbalanced' AND (r.count_check = 'UNBALANCED' OR r.amount_check = 'UNBALANCED')))
                ORDER BY f.id DESC OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""",
                Map.of("state", state, "limit", limit(limit)));
    }

    @GetMapping("/files/{id}/rtps")
    List<Map<String, Object>> rtpsOfFile(@PathVariable long id, @RequestParam(required = false) String status,
                                         @RequestParam(defaultValue = "200") int limit,
                                         @RequestParam(defaultValue = "0") int offset) {
        return store.rows("""
                SELECT r.instr_id, r.end_to_end_id, r.orgnl_pmt_inf_id, r.amount, r.debtor_iban, r.creditor_iban,
                       r.current_status, r.timed_out_from, r.last_reported_status, r.status_reason_code,
                       r.pain001_msg_id, r.payment_hold, d.msg_id AS document_msg_id
                FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :id AND (:status = '' OR r.current_status = :status)
                ORDER BY d.ordinal, r.doc_seq OFFSET :offset ROWS FETCH NEXT :limit ROWS ONLY""",
                Map.of("id", id, "status", status == null ? "" : status, "offset", Math.max(0, offset),
                        "limit", limit(limit)));
    }

    /** Everything about one RTP, in the order it happened. */
    @GetMapping("/rtps/{instrId}")
    Map<String, Object> rtp(@PathVariable String instrId) {
        Map<String, Object> r = new LinkedHashMap<>(store.row("""
                SELECT r.*, d.msg_id AS document_msg_id, d.inbound_file_id
                FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id WHERE r.instr_id = :id""",
                Map.of("id", instrId)).orElseThrow(() -> notFound("RTP " + instrId)));
        r.put("history", store.rows("""
                SELECT from_status, to_status, source_msg_id, changed_at FROM status_history
                WHERE instr_id = :id ORDER BY id""", Map.of("id", instrId)));
        r.put("paymentOutcomes", store.rows("""
                SELECT o.pain002_msg_id, o.status_level, o.status_code, o.reason_code, o.reason_text, o.result,
                       p.received_at
                FROM payment_outcome o JOIN inbound_pain002 p ON p.msg_id = o.pain002_msg_id
                WHERE o.instr_id = :id ORDER BY o.id""", Map.of("id", instrId)));
        r.put("statusReportItems", store.rows("""
                SELECT i.sts_id, i.pain014_msg_id, i.reported_status, i.reported_code, i.reason_code, p.created_at
                FROM status_report_item i JOIN outbound_pain014 p ON p.msg_id = i.pain014_msg_id
                WHERE i.instr_id = :id ORDER BY p.created_at""", Map.of("id", instrId)));
        r.put("exceptions", store.rows("""
                SELECT id, case_type, source_msg_id, opened_at, closed_at, detail, resolution
                FROM exception_case WHERE instr_id = :id ORDER BY id""", Map.of("id", instrId)));
        return r;
    }

    /** Find anything by id: InstrId, EndToEndId, a Document, pain.001, pain.002 or pain.014 MsgId. */
    @GetMapping("/search")
    List<Map<String, Object>> search(@RequestParam String q) {
        String term = q.trim();
        if (term.length() < 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Type at least 3 characters");
        }
        return store.rows("""
                SELECT 'RTP' AS kind, instr_id AS id, end_to_end_id AS label FROM rtp
                  WHERE instr_id = :q OR end_to_end_id = :q
                UNION ALL SELECT 'DOCUMENT', CAST(inbound_file_id AS VARCHAR(20)), msg_id FROM inbound_document WHERE msg_id = :q
                UNION ALL SELECT 'PAIN001', msg_id, msg_id FROM outbound_pain001 WHERE msg_id = :q
                UNION ALL SELECT 'PAIN002', msg_id, orgnl_msg_id FROM inbound_pain002 WHERE msg_id = :q
                UNION ALL SELECT 'PAIN014', msg_id, msg_id FROM outbound_pain014 WHERE msg_id = :q""",
                Map.of("q", term));
    }

    /** Outbound messages (pain.001 to the Payment App, pain.014 to creditors) without payloads. */
    @GetMapping("/messages")
    List<Map<String, Object>> messages(@RequestParam(required = false) String type,
                                       @RequestParam(defaultValue = "100") int limit) {
        return store.rows("""
                SELECT id, message_type, message_key, destination, created_at, published_at, attempts,
                       next_attempt_at, failed_at, last_error, archived_at
                FROM outbox_all WHERE (:type = '' OR message_type = :type)
                ORDER BY id DESC OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""",
                Map.of("type", type == null ? "" : type, "limit", limit(limit)));
    }

    @GetMapping(value = "/messages/{type}/{key}", produces = MediaType.APPLICATION_XML_VALUE)
    ResponseEntity<String> message(@PathVariable String type, @PathVariable String key) {
        if (!OUTBOUND_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "type must be PAIN001 or PAIN014");
        }
        return ResponseEntity.of(store.text("SELECT payload FROM outbox_all WHERE message_type = :t AND message_key = :k",
                Map.of("t", type, "k", key)));
    }

    @GetMapping("/pain002")
    List<Map<String, Object>> pain002s(@RequestParam(defaultValue = "100") int limit) {
        return store.rows("""
                SELECT p.msg_id, p.orgnl_msg_id, p.received_at, p.result,
                       (SELECT COUNT(*) FROM payment_outcome o WHERE o.pain002_msg_id = p.msg_id) AS items
                FROM inbound_pain002 p ORDER BY p.received_at DESC, p.msg_id OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""",
                Map.of("limit", limit(limit)));
    }

    @GetMapping("/pain002/{msgId}")
    Map<String, Object> pain002(@PathVariable String msgId) {
        Map<String, Object> p = new LinkedHashMap<>(store.row(
                "SELECT msg_id, orgnl_msg_id, received_at, result, payload FROM inbound_pain002 WHERE msg_id = :m",
                Map.of("m", msgId)).orElseThrow(() -> notFound("pain.002 " + msgId)));
        p.put("items", store.rows("""
                SELECT instr_id, status_level, orgnl_pmt_inf_id, orgnl_instr_id, orgnl_end_to_end_id, status_code,
                       reason_code, result FROM payment_outcome WHERE pain002_msg_id = :m ORDER BY id""",
                Map.of("m", msgId)));
        return p;
    }

    private static int limit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }
        return limit;
    }

    private static ResponseStatusException notFound(String what) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No " + what);
    }
}
