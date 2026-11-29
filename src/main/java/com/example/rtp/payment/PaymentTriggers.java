package com.example.rtp.payment;

import com.example.rtp.decision.RtpsDecided;
import com.example.rtp.shared.RuntimeSwitches;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Builds pain.001 after each round of Decisions (if rtp.payment.auto) and on a schedule as a safety net. */
@Component
class PaymentTriggers {

    private static final Logger log = LoggerFactory.getLogger(PaymentTriggers.class);

    private final PaymentService payments;
    private final PaymentProperties props;

    private final RuntimeSwitches switches;

    PaymentTriggers(PaymentService payments, PaymentProperties props, RuntimeSwitches switches) {
        this.payments = payments;
        this.props = props;
        this.switches = switches;
    }

    @EventListener
    void onDecided(RtpsDecided event) {
        if (props.auto() && switches.isOn(RuntimeSwitches.BUILD_AFTER_DECISIONS) && event.decided() > 0) {
            build();
        }
    }

    @Scheduled(fixedDelayString = "${rtp.payment.build-interval:PT30S}")
    void scheduled() {
        build();
    }

    private void build() {
        try {
            int files = payments.buildPayments();
            if (files > 0) {
                log.info("Queued {} pain.001 files", files);
            }
        } catch (RuntimeException e) {
            log.error("Building pain.001 failed; the accepted RTPs stay accepted and are retried", e);
        }
    }
}
