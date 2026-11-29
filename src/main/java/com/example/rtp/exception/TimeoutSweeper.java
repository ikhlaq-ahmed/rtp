package com.example.rtp.exception;

import com.example.rtp.lifecycle.ConcurrentStatusChangeException;
import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.lifecycle.StatusChanger;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Times out RTPs stuck past their SLA deadline (docs/plan.md "SLA defaults") and opens a TIMED_OUT exception
 * case for each. One transaction per RTP: a Payment Outcome racing the sweeper wins, and the sweeper skips it.
 * TIMED_OUT is not final (ADR-0002); a late pain.002 or pain.001 build still moves the RTP on and closes the case.
 */
@Component
public class TimeoutSweeper {

    private static final Logger log = LoggerFactory.getLogger(TimeoutSweeper.class);

    private final JdbcClient jdbc;
    private final StatusChanger statusChanger;
    private final ExceptionCases cases;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int batchSize;
    private final MeterRegistry meters;

    TimeoutSweeper(JdbcClient jdbc, StatusChanger statusChanger, ExceptionCases cases, TransactionTemplate tx,
                   Clock clock, @Value("${rtp.sla.batch-size:500}") int batchSize,
                   MeterRegistry meters) {
        this.meters = meters;
        this.jdbc = jdbc;
        this.statusChanger = statusChanger;
        this.cases = cases;
        this.tx = tx;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    private record Overdue(String instrId, LocalDateTime deadline) {
    }

    /** Returns the number of RTPs timed out. */
    public int sweep() {
        int total = 0;
        while (true) {
            List<Overdue> page = overdue();
            int timedOut = 0;
            for (Overdue o : page) {
                if (timeOut(o)) {
                    timedOut++;
                }
            }
            total += timedOut;
            // Stop on a short page, or when nothing on this page could be timed out (it would come back again).
            if (page.size() < batchSize || timedOut == 0) {
                return total;
            }
        }
    }

    @Scheduled(fixedDelayString = "${rtp.sla.sweep-interval:PT1M}")
    void scheduled() {
        try {
            int n = sweep();
            if (n > 0) {
                log.warn("Timed out {} RTPs past their SLA deadline", n);
            }
        } catch (RuntimeException e) {
            log.error("SLA sweep failed", e);
        }
    }

    private List<Overdue> overdue() {
        return jdbc.sql("""
                        SELECT instr_id, status_deadline FROM rtp
                        WHERE current_status IN ('RTP_ACCEPTED', 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH')
                          AND status_deadline <= :now
                        ORDER BY status_deadline OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""")
                .param("now", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("limit", batchSize)
                .query((rs, i) -> {
                    Timestamp t = rs.getTimestamp("status_deadline");
                    return new Overdue(rs.getString("instr_id"), t.toLocalDateTime());
                })
                .list();
    }

    private boolean timeOut(Overdue o) {
        try {
            return Boolean.TRUE.equals(tx.execute(s -> {
                Optional<RtpState> from = statusChanger.timeOutIfOverdue(o.instrId());
                from.ifPresent(state -> cases.openForRtp(ExceptionCaseType.TIMED_OUT, o.instrId(), null,
                        "No progress from " + state + " by its SLA deadline " + o.deadline() + "Z"));
                from.ifPresent(state -> meters.counter("rtp.sla.timeouts", "from", state.status().name()).increment());
                return from.isPresent();
            }));
        } catch (ConcurrentStatusChangeException e) {
            log.debug("RTP {} changed while being timed out; left for the next sweep", o.instrId());
            return false;
        }
    }
}
