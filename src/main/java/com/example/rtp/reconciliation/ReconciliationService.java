package com.example.rtp.reconciliation;

import com.example.rtp.exception.ExceptionCaseType;
import com.example.rtp.exception.ExceptionCases;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Per-file reconciliation. {@link #reconcile} computes live for the REST API. {@link #refresh} also saves the
 * snapshot and keeps exactly one open RECONCILIATION_BREAK case while a file doesn't balance, closing it when
 * the file balances again.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final ReconciliationStore store;
    private final ExceptionCases cases;
    private final TransactionTemplate tx;
    private final Clock clock;

    ReconciliationService(ReconciliationStore store, ExceptionCases cases, TransactionTemplate tx, Clock clock) {
        this.store = store;
        this.cases = cases;
        this.tx = tx;
        this.clock = clock;
    }

    public Optional<Reconciliation> reconcile(long fileId) {
        return store.facts(fileId).map(ReconciliationCalculator::reconcile);
    }

    public Optional<Reconciliation> refresh(long fileId) {
        try (var ignored = MDC.putCloseable("fileId", Long.toString(fileId))) {
            return tx.execute(s -> {
                Optional<Reconciliation> result = reconcile(fileId);
                result.filter(r -> "ACCEPTED".equals(r.fileStatus())).ifPresent(this::record);
                return result;
            });
        }
    }

    /** Refreshes every accepted file that isn't complete yet; returns how many were looked at. */
    public int refreshOpen(int limit) {
        List<Long> ids = store.openFileIds(limit);
        ids.forEach(this::refreshQuietly);
        return ids.size();
    }

    /** After a pain.002: refreshes the Inbound Files whose RTPs were in that pain.001. */
    public int refreshFilesOf(String pain001MsgId) {
        List<Long> ids = store.fileIdsOfPain001(pain001MsgId);
        ids.forEach(this::refreshQuietly);
        return ids.size();
    }

    private void refreshQuietly(long fileId) {
        try {
            refresh(fileId);
        } catch (RuntimeException e) {
            log.error("Reconciliation of inbound file {} failed; the next run retries", fileId, e);
        }
    }

    private void record(Reconciliation r) {
        store.saveSnapshot(r, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        boolean open = cases.hasOpenForFile(ExceptionCaseType.RECONCILIATION_BREAK, r.fileId());
        if (!r.balanced() && !open) {
            cases.openForFile(ExceptionCaseType.RECONCILIATION_BREAK, r.fileId(), null, describe(r));
        } else if (r.balanced() && open) {
            cases.closeOpenForFile(ExceptionCaseType.RECONCILIATION_BREAK, r.fileId(), "Balances again: " + describe(r));
        }
        if (r.complete()) {
            log.info("Inbound file {} is fully reconciled: {} RTPs, settled {}", r.fileId(), r.received(),
                    r.settledAmount().toPlainString());
        }
    }

    private static String describe(Reconciliation r) {
        return "received " + r.received() + " (count " + r.countCheck() + ", difference " + r.countDifference()
                + "), declared amount " + (r.declaredAmount() == null ? "n/a" : r.declaredAmount().toPlainString())
                + " (amount " + r.amountCheck()
                + (r.amountDifference() == null ? "" : ", difference " + r.amountDifference().toPlainString())
                + "), buckets " + r.buckets();
    }
}
