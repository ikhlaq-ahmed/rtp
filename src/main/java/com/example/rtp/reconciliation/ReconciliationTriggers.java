package com.example.rtp.reconciliation;

import com.example.rtp.outcome.PaymentOutcomesApplied;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reconciliation runs after every applied pain.002 and on a schedule (docs/plan.md "Reconciliation"). */
@Component
class ReconciliationTriggers {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationTriggers.class);

    private final ReconciliationService service;
    private final int batchSize;

    ReconciliationTriggers(ReconciliationService service, @Value("${rtp.reconciliation.batch-size:200}") int batchSize) {
        this.service = service;
        this.batchSize = batchSize;
    }

    /** Published after the pain.002's transaction committed; a failure here never affects the pain.002. */
    @EventListener
    void onOutcomes(PaymentOutcomesApplied event) {
        try {
            service.refreshFilesOf(event.pain001MsgId());
        } catch (RuntimeException e) {
            log.error("Reconciliation after pain.002 {} failed; the scheduled run retries", event.pain002MsgId(), e);
        }
    }

    @Scheduled(fixedDelayString = "${rtp.reconciliation.interval:PT5M}")
    void scheduled() {
        try {
            service.refreshOpen(batchSize);
        } catch (RuntimeException e) {
            log.error("Scheduled reconciliation failed", e);
        }
    }
}
