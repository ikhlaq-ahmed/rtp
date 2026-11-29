package com.example.rtp.decision;

import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.lifecycle.StatusChanger;
import com.example.rtp.shared.Text;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The automatic Decision: RECEIVED -> RTP_ACCEPTED or RTP_REJECTED. Status only; the Status Report
 * is produced later by the delta reporter (ADR-0001). Works in pages of 500, one transaction each, written in
 * batches (a few statements per page, not several per RTP).
 *
 * <p>Decisions are serialised in this JVM (one lock), so the duplicate rule sees every earlier
 * Decision. Running several instances needs a database lock here instead.
 */
@Service
public class DecisionService {

    private static final Logger log = LoggerFactory.getLogger(DecisionService.class);
    static final int PAGE_SIZE = 500;

    private final DecisionStore store;
    private final List<DecisionRule> rules;
    private final ExecutionDatePolicy executionDates;
    private final StatusChanger statusChanger;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();

    DecisionService(DecisionStore store, List<DecisionRule> decisionRules, ExecutionDatePolicy executionDates,
                    StatusChanger statusChanger, TransactionTemplate tx, Clock clock) {
        this.store = store;
        this.rules = decisionRules;
        this.executionDates = executionDates;
        this.statusChanger = statusChanger;
        this.tx = tx;
        this.clock = clock;
    }

    /** Decides every RTP of a loaded file still waiting. Returns how many were decided; 0 when rerun. */
    public int decideFile(long fileId) {
        try (var ignored = MDC.putCloseable("fileId", String.valueOf(fileId))) {
            return decideAll(() -> store.pendingInFile(fileId, PAGE_SIZE));
        }
    }

    /** Safety net: decides RTPs left RECEIVED for longer than {@code olderThan}, e.g. after a crash. */
    public int decideStale(Duration olderThan) {
        LocalDateTime before = LocalDateTime.ofInstant(clock.instant().minus(olderThan), ZoneOffset.UTC);
        return decideAll(() -> store.pendingSince(before, PAGE_SIZE));
    }

    private int decideAll(Supplier<List<DecisionInput>> nextPage) {
        lock.lock();
        long started = System.nanoTime();
        try {
            int total = 0;
            while (true) {
                List<DecisionInput> page = nextPage.get();
                if (page.isEmpty()) {
                    if (total > 0) {
                        log.info("Decided {} RTPs in {} ms ({} per second)", total, (System.nanoTime() - started) / 1_000_000, rate(total, started));
                    }
                    return total;
                }
                tx.executeWithoutResult(s -> decidePage(page));
                total += page.size();
                if (total % 5000 == 0) {
                    log.info("Decided {} RTPs so far ({} per second)", total, rate(total, started));
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private static long rate(int count, long startedNanos) {
        long ms = Math.max(1, (System.nanoTime() - startedNanos) / 1_000_000);
        return count * 1000L / ms;
    }

    /**
     * Evaluates the whole page in order, then writes it in a few batched statements: the status changes (through
     * StatusChanger.changeAll) and the Decision details. Rules load what they need once per page (prepare), and
     * an RTP accepted earlier in the page is visible to the duplicate rule for the RTPs after it.
     */
    private void decidePage(List<DecisionInput> page) {
        rules.forEach(r -> r.prepare(page));
        try {
            List<StatusChanger.Change> changes = new ArrayList<>(page.size());
            for (DecisionInput rtp : page) {
                try (var ignored = MDC.putCloseable("instrId", rtp.instrId());
                     var ignored2 = MDC.putCloseable("msgId", rtp.sourceMsgId())) {
                    Optional<Rejection> rejection = rules.stream()
                            .map(rule -> rule.evaluate(rtp))
                            .flatMap(Optional::stream)
                            .findFirst();
                    if (rejection.isPresent()) {
                        changes.add(new StatusChanger.Change(rtp.instrId(), RtpStatus.RTP_REJECTED, rtp.sourceMsgId(), null,
                                rejection.get().reasonCode(), Text.clip(rejection.get().text(), 105)));
                        log.info("RTP rejected: {} {}", rejection.get().reasonCode(), rejection.get().text());
                    } else {
                        // ExecutionDateRule passed, so there is an effective date.
                        LocalDate date = executionDates.effectiveDate(rtp.reqdExctnDt()).orElseThrow();
                        changes.add(new StatusChanger.Change(rtp.instrId(), RtpStatus.RTP_ACCEPTED, rtp.sourceMsgId(), date, null, null));
                        rules.forEach(r -> r.accepted(rtp));
                        log.debug("RTP accepted for execution on {}", date);
                    }
                }
            }
            // One batched UPDATE per page: status, deadline and the Decision details together.
            statusChanger.changeAll(changes);
        } finally {
            rules.forEach(DecisionRule::pageDone);
        }
    }
}
