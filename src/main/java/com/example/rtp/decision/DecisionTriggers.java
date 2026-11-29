package com.example.rtp.decision;

import com.example.rtp.ingest.InboundFileLoaded;
import com.example.rtp.shared.RuntimeSwitches;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * When Decisions happen: right after a file is loaded (if rtp.decision.auto), and on a schedule for
 * anything left behind. A failure here never fails the ingest; the sweeper picks the RTPs up again.
 */
@Component
class DecisionTriggers {

    private static final Logger log = LoggerFactory.getLogger(DecisionTriggers.class);

    private final DecisionService decisions;
    private final DecisionProperties props;
    private final ApplicationEventPublisher events;

    private final RuntimeSwitches switches;

    DecisionTriggers(DecisionService decisions, DecisionProperties props, ApplicationEventPublisher events,
                     RuntimeSwitches switches) {
        this.decisions = decisions;
        this.props = props;
        this.events = events;
        this.switches = switches;
    }

    @EventListener
    void onFileLoaded(InboundFileLoaded event) {
        if (!props.auto() || !switches.isOn(RuntimeSwitches.DECIDE_ON_LOAD)) {
            return;
        }
        int n;
        try {
            n = decisions.decideFile(event.fileId());
            log.info("Decided {} RTPs of inbound file {}", n, event.fileId());
        } catch (RuntimeException e) {
            log.error("Decisions for inbound file {} failed; the sweeper will retry", event.fileId(), e);
            return;
        }
        events.publishEvent(new RtpsDecided(n));
    }

    @Scheduled(fixedDelayString = "${rtp.decision.sweep-interval:PT1M}")
    void sweep() {
        try {
            int n = decisions.decideStale(props.sweepAfter());
            if (n > 0) {
                log.warn("Sweeper decided {} RTPs that had been waiting longer than {}", n, props.sweepAfter());
                events.publishEvent(new RtpsDecided(n));
            }
        } catch (RuntimeException e) {
            log.error("Decision sweep failed", e);
        }
    }
}
