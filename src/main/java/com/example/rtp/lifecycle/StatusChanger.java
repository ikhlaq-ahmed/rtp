package com.example.rtp.lifecycle;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single entry point for changing an RTP's status. Every change is checked against
 * {@link TransitionTable}, written with an optimistic version check together with the new status's SLA
 * deadline ({@link SlaPolicy}), and recorded in status_history.
 *
 * <p>Runs only inside the caller's transaction, so the status change commits atomically with
 * whatever the caller writes to the outbox (plan rule 5).
 */
@Service
public class StatusChanger {

    /** status_history.source_msg_id of a change made by the SLA sweeper rather than a message. */
    public static final String SLA_SOURCE = "SLA";

    private final RtpStateStore store;
    private final SlaPolicy sla;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    StatusChanger(RtpStateStore store, SlaPolicy sla, ApplicationEventPublisher events, Clock clock) {
        this.store = store;
        this.sla = sla;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Records the creation of newly inserted RTPs (null -> RECEIVED) in status_history. The insert
     * itself sets RECEIVED as the initial status; every later change goes through {@link #change}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCreated(List<Created> created) {
        store.appendCreatedHistory(created, clock.instant());
    }

    public record Created(String instrId, String sourceMsgId) {
    }

    /** The RTP's state as of now, for callers that must classify before they change (ADR-0004). */
    @Transactional(propagation = Propagation.MANDATORY)
    public RtpState current(String instrId) {
        return load(instrId).state();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public RtpState change(String instrId, RtpStatus target, String sourceMsgId) {
        return apply(load(instrId), target, sourceMsgId);
    }

    /**
     * One change for {@link #changeAll}. The optional details are written in the same UPDATE as the status, so a
     * Decision costs one row write instead of two: the execution date of an accepted RTP, the reason of a rejected one.
     */
    public record Change(String instrId, RtpStatus target, String sourceMsgId, LocalDate executionDate,
                         String reasonCode, String reasonText) {
        public Change(String instrId, RtpStatus target, String sourceMsgId) {
            this(instrId, target, sourceMsgId, null, null, null);
        }
    }

    /**
     * {@link #change} for many RTPs at once, for bulk steps such as a page of Decisions: one read, one batched
     * optimistic write and one batched history insert instead of three statements per RTP. Same rules: every
     * transition is checked first, and if any RTP moved on in the meantime the whole call fails
     * ({@link ConcurrentStatusChangeException}), so the caller's transaction rolls back and nothing is half done.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void changeAll(List<Change> requested) {
        if (requested.isEmpty()) {
            return;
        }
        // Rows are written (and locked) in instr_id order, the lock order of every multi-row writer of rtp.
        List<Change> changes = requested.stream().sorted(java.util.Comparator.comparing(Change::instrId)).toList();
        Map<String, RtpStateStore.Versioned> current = store.loadAll(changes.stream().map(Change::instrId).toList());
        if (current.size() != changes.size()) {
            Set<String> seen = new HashSet<>();
            for (Change c : changes) {
                if (!seen.add(c.instrId())) {
                    throw new IllegalArgumentException("RTP " + c.instrId() + " appears twice in one changeAll");
                }
                if (!current.containsKey(c.instrId())) {
                    throw new RtpNotFoundException(c.instrId());
                }
            }
        }
        Instant now = clock.instant();
        List<RtpStateStore.Write> writes = new ArrayList<>(changes.size());
        List<RtpStateStore.HistoryRow> history = new ArrayList<>(changes.size());
        for (Change c : changes) {
            RtpStateStore.Versioned v = current.get(c.instrId());
            RtpState next = TransitionTable.next(v.state(), c.target());
            // The deadline uses the execution date known before this change, exactly as change() does.
            writes.add(new RtpStateStore.Write(v, next, sla.deadline(next.status(), now, v.executionDate()),
                    c.executionDate(), c.reasonCode(), c.reasonText()));
            history.add(new RtpStateStore.HistoryRow(c.instrId(), v.state().status(), next.status(), c.sourceMsgId()));
        }
        List<String> lost = store.compareAndSetAll(writes, now);
        if (!lost.isEmpty()) {
            io.micrometer.core.instrument.Metrics.counter("rtp.db.contention", "kind", "optimistic").increment(lost.size());
            throw new ConcurrentStatusChangeException(lost.getFirst(), current.get(lost.getFirst()).version());
        }
        store.appendHistoryAll(history, now);
        for (int i = 0; i < changes.size(); i++) {
            RtpStateStore.Versioned v = current.get(changes.get(i).instrId());
            if (v.state().status() == RtpStatus.TIMED_OUT) {
                events.publishEvent(new RtpRecoveredFromTimeout(v.instrId(), v.state().timedOutFrom(),
                        writes.get(i).next().status(), changes.get(i).sourceMsgId()));
            }
        }
    }

    /**
     * Moves the RTP to TIMED_OUT if, as of now, it sits in a timeable status past its deadline. The check
     * and the write happen against the same version, so an RTP that moved on in the meantime is left alone.
     *
     * @return the state it timed out from, or empty if it wasn't overdue
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RtpState> timeOutIfOverdue(String instrId) {
        RtpStateStore.Versioned current = load(instrId);
        Instant now = clock.instant();
        if (!RtpState.TIMEABLE.contains(current.state().status()) || current.deadline() == null
                || current.deadline().isAfter(now)) {
            return Optional.empty();
        }
        apply(current, RtpStatus.TIMED_OUT, SLA_SOURCE);
        return Optional.of(current.state());
    }

    private RtpStateStore.Versioned load(String instrId) {
        return store.load(instrId).orElseThrow(() -> new RtpNotFoundException(instrId));
    }

    private RtpState apply(RtpStateStore.Versioned current, RtpStatus target, String sourceMsgId) {
        RtpState next = TransitionTable.next(current.state(), target);
        Instant now = clock.instant();
        Instant deadline = sla.deadline(next.status(), now, current.executionDate());
        if (!store.compareAndSet(current, next, deadline, now)) {
            io.micrometer.core.instrument.Metrics.counter("rtp.db.contention", "kind", "optimistic").increment();
            throw new ConcurrentStatusChangeException(current.instrId(), current.version());
        }
        store.appendHistory(current.instrId(), current.state().status(), next.status(), sourceMsgId, now);
        if (current.state().status() == RtpStatus.TIMED_OUT) {
            events.publishEvent(new RtpRecoveredFromTimeout(current.instrId(), current.state().timedOutFrom(),
                    next.status(), sourceMsgId));
        }
        return next;
    }
}
