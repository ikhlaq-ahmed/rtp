package com.example.rtp.outcome;

import com.example.rtp.exception.ExceptionCaseType;
import com.example.rtp.exception.ExceptionCases;
import com.example.rtp.lifecycle.InvalidTransitionException;
import com.example.rtp.lifecycle.RtpNotFoundException;
import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.lifecycle.StatusChanger;
import com.example.rtp.outcome.OutcomeClassifier.Verdict;
import com.example.rtp.outcome.Pain002Receipt.Disposition;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Applies one pain.002 (plan rule 7), the only evidence of a Payment Outcome. The whole message is one
 * transaction: the MsgId claim (dedupe), every status change with its history, the payment_outcome rows
 * and any exception cases. A crash or a transient error rolls it all back and the message is redelivered.
 *
 * <p>Errors that redelivery cannot fix (not a pain.002, an impossible transition) are terminal: the
 * message is consumed and an exception case opened, never dropped silently (plan rule 10). Phase 8 also
 * routes them to the L2 DLQ. Everything else propagates, so the JMS session rolls back and retries.
 */
@Service
public class OutcomeService {

    private static final Logger log = LoggerFactory.getLogger(OutcomeService.class);

    private final Pain002Reader reader;
    private final OutcomeResolver resolver;
    private final Pain002Store store;
    private final StatusChanger statusChanger;
    private final ExceptionCases exceptionCases;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final MeterRegistry meters;

    OutcomeService(Pain002Reader reader, OutcomeResolver resolver, Pain002Store store, StatusChanger statusChanger,
                   ExceptionCases exceptionCases, TransactionTemplate tx, ApplicationEventPublisher events,
                   Clock clock, MeterRegistry meters) {
        this.meters = meters;
        this.reader = reader;
        this.resolver = resolver;
        this.store = store;
        this.statusChanger = statusChanger;
        this.exceptionCases = exceptionCases;
        this.tx = tx;
        this.events = events;
        this.clock = clock;
    }

    public Pain002Receipt receive(String xml) {
        Pain002Report report;
        try {
            report = reader.read(xml);
        } catch (InvalidPain002Exception e) {
            tx.executeWithoutResult(s -> exceptionCases.openForMessage(ExceptionCaseType.TERMINAL_ERROR, e.msgId(),
                    "Invalid pain.002 consumed from the queue: " + e.getMessage()));
            count(Disposition.INVALID);
            return Pain002Receipt.of(e.msgId(), Disposition.INVALID);
        }
        try (var ignored = MDC.putCloseable("msgId", report.msgId())) {
            Pain002Receipt receipt;
            try {
                receipt = tx.execute(s -> apply(report, xml));
            } catch (DuplicateKeyException e) {
                receipt = Pain002Receipt.of(report.msgId(), Disposition.DUPLICATE); // a concurrent delivery won
            } catch (InvalidTransitionException | RtpNotFoundException e) {
                receipt = fail(report, xml, e);
            }
            log.info("pain.002 {} for pain.001 {}: {} {}", report.msgId(), report.orgnlMsgId(),
                    receipt.disposition(), receipt.items());
            if (receipt.disposition() == Disposition.PROCESSED) {
                events.publishEvent(new PaymentOutcomesApplied(report.msgId(), report.orgnlMsgId(),
                        receipt.count(OutcomeResult.APPLIED)));
            }
            count(receipt.disposition());
            return receipt;
        }
    }

    private void count(Disposition disposition) {
        meters.counter("rtp.pain002.received", "disposition", disposition.name()).increment();
    }

    /** For a JMS message whose body isn't text at all. */
    public void receiveUnreadable(String detail) {
        tx.executeWithoutResult(s -> exceptionCases.openForMessage(ExceptionCaseType.TERMINAL_ERROR, null, detail));
    }

    private Pain002Receipt apply(Pain002Report report, String xml) {
        String msgId = report.msgId();
        if (store.exists(msgId)) {
            return Pain002Receipt.of(msgId, Disposition.DUPLICATE);
        }
        store.insertMessage(msgId, report.orgnlMsgId(), now(), xml, null);

        if (!report.orgnlMsgNmId().startsWith("pain.001") || !store.pain001Exists(report.orgnlMsgId())) {
            exceptionCases.openForMessage(ExceptionCaseType.UNMATCHED_PAIN002, msgId, "OrgnlMsgId "
                    + report.orgnlMsgId() + " (" + report.orgnlMsgNmId() + ") is not a pain.001 we sent");
            store.setResult(msgId, OutcomeResult.UNMATCHED.name());
            return Pain002Receipt.of(msgId, Disposition.UNMATCHED);
        }

        List<ResolvedOutcome> resolved = resolver.resolve(report, store.paymentsOf(report.orgnlMsgId()));
        // Rows are locked as they are updated. Every multi-row writer of rtp updates in instr_id order (the
        // Status Report writer and the pain.001 builder too), so two of them can wait for each other but never
        // deadlock. A stable sort: two outcomes for the same Payment keep their order.
        OutcomeResult[] results = new OutcomeResult[resolved.size()];
        java.util.stream.IntStream.range(0, resolved.size()).boxed()
                .filter(i -> resolved.get(i).matched())
                .sorted(java.util.Comparator.comparing((Integer i) -> resolved.get(i).payment().instrId()))
                .forEach(i -> results[i] = applyOne(msgId, resolved.get(i)));

        List<Pain002Store.Item> items = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
        for (int i = 0; i < resolved.size(); i++) {
            ResolvedOutcome o = resolved.get(i);
            OutcomeResult result;
            if (!o.matched()) {
                result = OutcomeResult.UNMATCHED;
                unmatched.add(describe(o));
            } else {
                result = results[i];
            }
            items.add(new Pain002Store.Item(o.matched() ? o.payment().instrId() : null, o.level(), o.orgnlPmtInfId(),
                    o.orgnlInstrId(), o.orgnlEndToEndId(), o.stsId(), o.status(), result));
        }
        store.insertItems(msgId, items);
        if (!unmatched.isEmpty()) {
            exceptionCases.openForMessage(ExceptionCaseType.UNMATCHED_PAIN002, msgId, unmatched.size()
                    + " entries match no Payment of pain.001 " + report.orgnlMsgId() + ": " + String.join("; ", unmatched));
        }

        Map<OutcomeResult, Integer> counts = new EnumMap<>(OutcomeResult.class);
        items.forEach(i -> counts.merge(i.result(), 1, Integer::sum));
        store.setResult(msgId, OutcomeResult.summarise(counts.keySet()).name());
        return new Pain002Receipt(msgId, Disposition.PROCESSED, counts);
    }

    private OutcomeResult applyOne(String msgId, ResolvedOutcome o) {
        Optional<RtpStatus> target = OutcomeClassifier.target(o.status().code());
        if (target.isEmpty()) {
            return OutcomeResult.NO_CHANGE;
        }
        String instrId = o.payment().instrId();
        RtpState current = statusChanger.current(instrId);
        Verdict verdict = OutcomeClassifier.classify(current, target.get());
        switch (verdict) {
            case STALE -> {
                return OutcomeResult.SUPERSEDED;
            }
            case CONFLICT -> {
                exceptionCases.openForRtp(ExceptionCaseType.CONFLICTING_OUTCOME, instrId, msgId,
                        "pain.002 " + msgId + " reports " + o.status().code()
                                + (o.status().reasonCode() == null ? "" : " (" + o.status().reasonCode() + ")")
                                + " at " + o.level() + " level, but the RTP is already " + current + "; status kept");
                return OutcomeResult.CONFLICT;
            }
            default -> {
                // APPLY, or INVALID: the transition table throws InvalidTransitionException for the latter
                statusChanger.change(instrId, target.get(), msgId);
                store.setReason(instrId, o.status());
                return OutcomeResult.APPLIED;
            }
        }
    }

    private Pain002Receipt fail(Pain002Report report, String xml, RuntimeException cause) {
        log.error("pain.002 {} cannot be applied; consumed as FAILED", report.msgId(), cause);
        try {
            tx.executeWithoutResult(s -> {
                store.insertMessage(report.msgId(), report.orgnlMsgId(), now(), xml, "FAILED");
                exceptionCases.openForMessage(ExceptionCaseType.TERMINAL_ERROR, report.msgId(),
                        "pain.002 for pain.001 " + report.orgnlMsgId() + " cannot be applied: " + cause.getMessage());
            });
        } catch (DuplicateKeyException e) {
            return Pain002Receipt.of(report.msgId(), Disposition.DUPLICATE);
        }
        return Pain002Receipt.of(report.msgId(), Disposition.FAILED);
    }

    private static String describe(ResolvedOutcome o) {
        return "OrgnlPmtInfId=" + o.orgnlPmtInfId()
                + (o.orgnlInstrId() == null ? "" : " OrgnlInstrId=" + o.orgnlInstrId())
                + (o.orgnlEndToEndId() == null ? "" : " OrgnlEndToEndId=" + o.orgnlEndToEndId())
                + " " + o.level() + "=" + o.status().code();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
