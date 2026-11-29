package com.example.rtp.payment;

import com.example.rtp.exception.ExceptionCaseType;
import com.example.rtp.exception.ExceptionCases;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.lifecycle.StatusChanger;
import com.example.rtp.outbox.OutboxWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Accepted RTPs become Payments in pain.001 files. For each file, in one transaction (plan rule 5):
 * the pain.001 rows, the RTP links, RTP_ACCEPTED -> IN_PAIN001 for every RTP, and the outbox message.
 * The XML is built and schema-validated before the transaction starts writing.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    static final String MESSAGE_TYPE = "PAIN001";

    private final PaymentStore store;
    private final Pain001Planner planner;
    private final Pain001Writer writer;
    private final StatusChanger statusChanger;
    private final OutboxWriter outbox;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final PaymentProperties props;
    private final ExceptionCases exceptionCases;
    private final ReentrantLock lock = new ReentrantLock();

    PaymentService(PaymentStore store, Pain001Planner planner, Pain001Writer writer, StatusChanger statusChanger,
                   OutboxWriter outbox, TransactionTemplate tx, Clock clock, PaymentProperties props,
                   ExceptionCases exceptionCases) {
        this.store = store;
        this.planner = planner;
        this.writer = writer;
        this.statusChanger = statusChanger;
        this.outbox = outbox;
        this.tx = tx;
        this.clock = clock;
        this.props = props;
        this.exceptionCases = exceptionCases;
    }

    /** Builds pain.001 files for every accepted RTP not yet in one. Returns the number of files created. */
    public int buildPayments() {
        lock.lock();
        try {
            int files = 0;
            while (true) {
                List<PaymentLine> lines = store.acceptedLines(props.maxPerCycle(), props.defaultServiceLevel());
                if (lines.isEmpty()) {
                    return files;
                }
                boolean held = false;
                for (PlannedFile file : planner.plan(lines)) {
                    try {
                        persist(file);
                        files++;
                    } catch (Pain001Writer.InvalidPain001Exception e) {
                        hold(file, e);
                        held = true;
                    }
                }
                // After a hold, plan again: the good Payments of the rejected file still have to go out.
                if (!held && lines.size() < props.maxPerCycle()) {
                    return files;
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * A file failed XSD validation. Finds the Payments that fail on their own and holds them, so they no longer
     * block every later pain.001; each gets a TERMINAL_ERROR case and stays RTP_ACCEPTED (it will time out and
     * be visible). If no single Payment fails alone, the whole file is held so the builder always makes progress.
     */
    private void hold(PlannedFile file, Pain001Writer.InvalidPain001Exception cause) {
        List<PaymentLine> all = file.pmtInfs().stream().flatMap(p -> p.lines().stream()).toList();
        List<PaymentLine> culprits = new java.util.ArrayList<>();
        java.util.Map<String, String> reasons = new java.util.HashMap<>();
        for (PlannedPmtInf p : file.pmtInfs()) {
            for (PaymentLine line : p.lines()) {
                try {
                    writer.write(new PlannedFile(file.msgId(), List.of(new PlannedPmtInf(p.pmtInfId(), p.key(),
                            List.of(line)))), clock.instant());
                } catch (Pain001Writer.InvalidPain001Exception e) {
                    culprits.add(line);
                    reasons.put(line.instrId(), e.getMessage());
                }
            }
        }
        List<PaymentLine> toHold = culprits.isEmpty() ? all : culprits;
        tx.executeWithoutResult(s -> {
            for (PaymentLine line : toHold) {
                String reason = reasons.getOrDefault(line.instrId(), cause.getMessage());
                store.hold(line.instrId(), reason);
                exceptionCases.openForRtp(ExceptionCaseType.TERMINAL_ERROR, line.instrId(), null,
                        "Held out of pain.001: " + reason);
            }
        });
        log.error("pain.001 {} failed validation; held {} of its {} Payments", file.msgId(), toHold.size(), all.size());
    }

    private void persist(PlannedFile file) {
        try (var ignored = MDC.putCloseable("msgId", file.msgId())) {
            Instant now = clock.instant();
            String xml = writer.write(file, now);
            tx.executeWithoutResult(s -> {
                store.insertFile(file, LocalDateTime.ofInstant(now, ZoneOffset.UTC));
                store.link(file);
                // instr_id order, like every multi-row writer of rtp; the XML keeps its PmtInf order
                file.pmtInfs().stream().flatMap(p -> p.lines().stream()).map(PaymentLine::instrId).sorted()
                        .forEach(id -> statusChanger.change(id, RtpStatus.IN_PAIN001, file.msgId()));
                outbox.enqueue(props.queue(), MESSAGE_TYPE, file.msgId(), xml,
                        Map.of("rtpMessageType", MESSAGE_TYPE, "rtpMessageId", file.msgId()));
            });
            log.info("pain.001 {} queued: {} Payments in {} PmtInf, CtrlSum {}",
                    file.msgId(), file.nbOfTxs(), file.pmtInfs().size(), file.ctrlSum().toPlainString());
        }
    }
}
