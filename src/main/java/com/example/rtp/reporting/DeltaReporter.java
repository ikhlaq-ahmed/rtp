package com.example.rtp.reporting;

import com.example.rtp.exception.ExceptionCaseType;
import com.example.rtp.exception.ExceptionCases;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.outbox.OutboxWriter;
import com.example.rtp.shared.Ids;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The only producer of Status Reports (ADR-0001). Each run sends, per pain.013 Document, one pain.014 covering
 * every RTP whose reportable status ({@link ReportedStatus}) differs from what was last reported, with a new
 * MsgId and a new StsId per item. In one transaction per report: the pain.014 rows, last_reported_status for
 * every item, and the outbox message. A Document rejected as a whole gets one group-level RJCT report.
 */
@Service
public class DeltaReporter {

    private static final Logger log = LoggerFactory.getLogger(DeltaReporter.class);
    static final String MESSAGE_TYPE = "PAIN014";

    /** Thrown when another reporter advanced an RTP first; the transaction rolls back and the next run retries. */
    static final class ReportedConcurrently extends RuntimeException {
        ReportedConcurrently(String instrId) {
            super("RTP " + instrId + " was reported concurrently");
        }
    }

    private final ReportingStore store;
    private final Pain014Writer writer;
    private final OutboxWriter outbox;
    private final ExceptionCases cases;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ReportingProperties props;
    private final JdbcClient jdbc;
    private final MeterRegistry meters;
    private final ReentrantLock lock = new ReentrantLock();

    DeltaReporter(ReportingStore store, Pain014Writer writer, OutboxWriter outbox, ExceptionCases cases,
                  TransactionTemplate tx, Clock clock, ReportingProperties props, JdbcClient jdbc,
                  MeterRegistry meters) {
        this.meters = meters;
        this.store = store;
        this.writer = writer;
        this.outbox = outbox;
        this.cases = cases;
        this.tx = tx;
        this.clock = clock;
        this.props = props;
        this.jdbc = jdbc;
    }

    /** Returns the number of pain.014 written. */
    public int report() {
        lock.lock();
        try {
            int reports = 0;
            for (long doc : store.groupRejectionsDue(props.documentsPerRun())) {
                reports += guarded(doc, () -> reportGroupRejection(doc));
            }
            for (long doc : store.documentsDue(props.documentsPerRun())) {
                reports += guarded(doc, () -> reportDeltas(doc));
            }
            return reports;
        } finally {
            lock.unlock();
        }
    }

    @Scheduled(fixedDelayString = "${rtp.reporting.interval:PT1M}")
    void scheduled() {
        try {
            int n = report();
            if (n > 0) {
                log.info("Wrote {} Status Reports", n);
            }
        } catch (RuntimeException e) {
            log.error("Delta reporter run failed", e);
        }
    }

    private int reportGroupRejection(long documentId) {
        StatusReport.OriginalDocument doc = store.document(documentId).orElseThrow();
        StatusReport.GroupStatus group = store.groupStatus(documentId).orElseThrow();
        return tx.execute(s -> {
            StatusReport report = new StatusReport(Ids.newId(), clock.instant(), doc, group, List.of());
            send(report, group.code());
            return 1;
        });
    }

    /** One Document; loops while it has more changes than fit in one report. */
    private int reportDeltas(long documentId) {
        StatusReport.OriginalDocument doc = store.document(documentId).orElseThrow();
        int reports = 0;
        while (true) {
            Integer sent = tx.execute(s -> reportPage(doc));
            if (sent == null || sent < 0) {
                return reports;
            }
            reports += sent;
        }
    }

    /** Returns 1 if a report was written, 0 if the page only cleared flags, -1 when nothing is due any more. */
    private int reportPage(StatusReport.OriginalDocument doc) {
        List<ReportingStore.DueRtp> due = store.dueRtps(doc.id(), props.maxItemsPerReport());
        if (due.isEmpty()) {
            return -1;
        }
        // Mark first: if someone else reported one of them, nothing of this report is sent. Marked in instr_id
        // order, the lock order every multi-row writer of rtp uses (pain.002, pain.001 builder), so this can
        // never deadlock with them; the report itself still lists the RTPs in file order.
        for (ReportingStore.DueRtp rtp : due.stream().sorted(java.util.Comparator.comparing(ReportingStore.DueRtp::instrId)).toList()) {
            Optional<RtpStatus> toReport = ReportedStatus.of(rtp.current(), props.reportPaymentOutcomes());
            boolean changed = toReport.isPresent() && toReport.get() != rtp.lastReported();
            if (!store.markReported(rtp, changed ? toReport.get() : rtp.lastReported())) {
                throw new ReportedConcurrently(rtp.instrId());
            }
        }
        List<StatusReport.Item> items = new ArrayList<>();
        List<ReportingStore.ReportedItem> stored = new ArrayList<>();
        for (ReportingStore.DueRtp rtp : due) {
            Optional<RtpStatus> toReport = ReportedStatus.of(rtp.current(), props.reportPaymentOutcomes());
            boolean changed = toReport.isPresent() && toReport.get() != rtp.lastReported();
            if (!changed) {
                continue; // an internal step (e.g. RTP_ACCEPTED -> IN_PAIN001): nothing new for the creditor
            }
            String code = ReportedStatus.isoCode(toReport.get());
            boolean rejected = "RJCT".equals(code);
            String reasonCode = rejected ? rtp.reasonCode() : null;
            String reasonText = rejected ? rtp.reasonText() : null;
            String stsId = Ids.newId();
            items.add(new StatusReport.Item(stsId, rtp.instrId(), rtp.orgnlPmtInfId(), rtp.orgnlInstrId(),
                    rtp.endToEndId(), code, reasonCode, reasonText));
            stored.add(new ReportingStore.ReportedItem(stsId, rtp.instrId(), toReport.get(), code, reasonCode,
                    reasonText));
        }
        if (items.isEmpty()) {
            return 0;
        }
        StatusReport report = new StatusReport(Ids.newId(), clock.instant(), doc, null, items);
        send(report, null);
        store.insertItems(report.msgId(), stored);
        return 1;
    }

    private void send(StatusReport report, String groupStatus) {
        String xml = writer.write(report);
        store.insertReport(report.msgId(), report.document().id(), groupStatus, report.items().size(), now());
        outbox.enqueue(props.destination(), MESSAGE_TYPE, report.msgId(), xml,
                Map.of("rtpMessageType", MESSAGE_TYPE, "rtpMessageId", report.msgId()));
        meters.counter("rtp.status_reports.written", "level", groupStatus == null ? "TX" : "GROUP").increment();
        log.info("pain.014 {} for Document {}: {} items{}", report.msgId(), report.document().msgId(),
                report.items().size(), groupStatus == null ? "" : ", group " + groupStatus);
    }

    /**
     * Runs one Document's work. A transient failure or a concurrent reporter is retried next run. Anything else
     * (an unwritable report) opens one TERMINAL_ERROR case per file, so it is never dropped silently.
     */
    private int guarded(long documentId, java.util.function.IntSupplier work) {
        try (var ignored = MDC.putCloseable("documentId", Long.toString(documentId))) {
            return work.getAsInt();
        } catch (ReportedConcurrently | DataAccessException e) {
            io.micrometer.core.instrument.Metrics.counter("rtp.db.contention", "kind", e instanceof ReportedConcurrently ? "report_conflict" : "transient").increment();
            log.warn("Status Report for Document {} deferred to the next run: {}", documentId, e.getMessage());
            return 0;
        } catch (RuntimeException e) {
            log.error("Status Report for Document {} cannot be written", documentId, e);
            openCaseOnce(documentId, e);
            return 0;
        }
    }

    private void openCaseOnce(long documentId, RuntimeException cause) {
        try {
            tx.executeWithoutResult(s -> {
                long fileId = jdbc.sql("SELECT inbound_file_id FROM inbound_document WHERE id = :id")
                        .param("id", documentId).query(Long.class).single();
                if (!cases.hasOpenForFile(ExceptionCaseType.TERMINAL_ERROR, fileId)) {
                    cases.openForFile(ExceptionCaseType.TERMINAL_ERROR, fileId, null,
                            "Status Report for Document " + documentId + " cannot be written: " + cause.getMessage());
                }
            });
        } catch (RuntimeException e) {
            log.error("Could not open an exception case for Document {}", documentId, e);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
