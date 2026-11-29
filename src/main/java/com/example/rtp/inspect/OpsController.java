package com.example.rtp.inspect;

import com.example.rtp.decision.DecisionService;
import com.example.rtp.exception.TimeoutSweeper;
import com.example.rtp.observability.StateGauges;
import com.example.rtp.outbox.OutboxHousekeeping;
import com.example.rtp.outbox.OutboxPublisher;
import com.example.rtp.payment.PaymentService;
import com.example.rtp.reconciliation.ReconciliationService;
import com.example.rtp.reporting.DeltaReporter;
import com.example.rtp.shared.RuntimeSwitches;
import com.example.rtp.shared.ScheduleControl;
import java.time.Duration;
import java.util.Map;
import java.util.function.IntSupplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Operations for the workbench and for support: run a scheduled job now, pause or resume scheduled jobs, switch
 * the event-driven steps on or off, and (local profile only) empty the database. Every job is safe to run at any
 * time (each is idempotent and guarded). Off unless rtp.ops.enabled=true.
 */
@RestController
@RequestMapping("/api/ops")
@ConditionalOnProperty(name = "rtp.ops.enabled", havingValue = "true")
class OpsController {

    private final Map<String, IntSupplier> jobs;
    private final ScheduleControl schedules;
    private final RuntimeSwitches switches;
    private final DataReset reset;
    private final boolean resetEnabled;
    private final com.example.rtp.ingest.IngestControl ingestControl;

    OpsController(DecisionService decisions, PaymentService payments, OutboxPublisher outbox, DeltaReporter reporter,
                  TimeoutSweeper sweeper, ReconciliationService reconciliation, StateGauges gauges, OutboxHousekeeping housekeeping,
                  com.example.rtp.observability.FinishedTally tally, com.example.rtp.ingest.IngestControl ingestControl,
                  ScheduleControl schedules, RuntimeSwitches switches, DataReset reset,
                  @Value("${rtp.ops.reset-enabled:false}") boolean resetEnabled) {
        this.schedules = schedules;
        this.switches = switches;
        this.reset = reset;
        this.resetEnabled = resetEnabled;
        this.ingestControl = ingestControl;
        this.jobs = Map.of(
                "decide", () -> decisions.decideStale(Duration.ZERO),
                "build-payments", payments::buildPayments,
                "publish-outbox", outbox::publishDue,
                "report", reporter::report,
                "sweep-timeouts", sweeper::sweep,
                "reconcile", () -> reconciliation.refreshOpen(1000),
                "housekeep-outbox", housekeeping::purge,
                "recount-tally", () -> {
                    tally.recount();   // full count of the rtp table: for repair, off-peak
                    return 0;
                },
                "refresh-metrics", () -> {
                    gauges.refresh();
                    return 0;
                });
    }

    /**
     * Pauses the loading of one Inbound File: its Spring Batch job stops at the next chunk boundary and the poller
     * leaves it alone until resumed (IngestControl). 404 for an unknown file, 409 if it is no longer loading.
     */
    @PostMapping("/ingest/{fileId}/pause")
    com.example.rtp.ingest.IngestControl.State pauseIngest(@PathVariable long fileId) {
        return ingestCall(() -> ingestControl.pause(fileId));
    }

    /** Resumes it: the poller restarts the job from its last committed chunk on its next poll. */
    @PostMapping("/ingest/{fileId}/resume")
    com.example.rtp.ingest.IngestControl.State resumeIngest(@PathVariable long fileId) {
        return ingestCall(() -> ingestControl.resume(fileId));
    }

    /** Whether the file is paused, and its loading job's status and chunk counters. */
    @GetMapping("/ingest/{fileId}")
    com.example.rtp.ingest.IngestControl.State ingestState(@PathVariable long fileId) {
        return ingestCall(() -> ingestControl.state(fileId));
    }

    private static com.example.rtp.ingest.IngestControl.State ingestCall(
            java.util.function.Supplier<com.example.rtp.ingest.IngestControl.State> call) {
        try {
            return call.get();
        } catch (com.example.rtp.ingest.IngestControl.NotPausable e) {
            throw new ResponseStatusException(e.unknown() ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT, e.getMessage());
        }
    }

    /** {@code POST /api/ops/{job}}: decide, build-payments, publish-outbox, report, sweep-timeouts, reconcile, housekeep-outbox. */
    @PostMapping("/{job}")
    Map<String, Object> run(@PathVariable String job) {
        IntSupplier work = jobs.get(job);
        if (work == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown job " + job + "; one of " + jobs.keySet());
        }
        long start = System.nanoTime();
        int result = work.getAsInt();
        return Map.of("job", job, "result", result, "millis", (System.nanoTime() - start) / 1_000_000);
    }

    /** Every scheduled job with its interval, state, last and next run; and the event-driven switches. */
    @GetMapping("/schedules")
    Map<String, Object> schedules() {
        return Map.of("jobs", schedules.list(), "switches", switches.all(), "resetEnabled", resetEnabled);
    }

    record Enabled(boolean enabled) {
    }

    @PutMapping("/schedules/{id}")
    ResponseEntity<ScheduleControl.Job> setSchedule(@PathVariable String id, @RequestBody Enabled body) {
        return ResponseEntity.of(schedules.setEnabled(id, body.enabled()));
    }

    @PutMapping("/switches/{name}")
    Map<String, Boolean> setSwitch(@PathVariable String name, @RequestBody Enabled body) {
        try {
            switches.set(name, body.enabled());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
        return switches.all();
    }

    /** Empties the database (schema stays). Local profile only. */
    @PostMapping("/reset")
    Map<String, Object> reset() {
        if (!resetEnabled) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Data reset is disabled (rtp.ops.reset-enabled=false)");
        }
        long start = System.nanoTime();
        Map<String, Integer> deleted = reset.reset();
        return Map.of("deleted", deleted, "millis", (System.nanoTime() - start) / 1_000_000);
    }
}
