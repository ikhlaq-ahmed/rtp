package com.example.rtp.ingest;

import com.example.rtp.exception.ExceptionCaseType;
import com.example.rtp.exception.ExceptionCases;
import com.example.rtp.shared.Sha256;
import com.example.rtp.shared.Trace;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ingests one Inbound File, in this order:
 * <ol>
 *   <li>register it and dedupe by SHA-256 (an exact re-delivery of an incomplete file resumes it instead);</li>
 *   <li>precheck: XSD, Document discovery, control totals; no database writes;</li>
 *   <li>dedupe each Document by sender + MsgId;</li>
 *   <li>store the Documents; on a control-totals mismatch reject the whole file here;</li>
 *   <li>load the RTPs with the chunked batch job, then mark the file ACCEPTED.</li>
 * </ol>
 * Duplicates and fatal schema errors open an exception case and never produce a Status Report.
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final InboundFileStore files;
    private final Pain013Precheck precheck;
    private final IngestRuns runs;
    private final ExceptionCases exceptionCases;
    private final JobOperator jobOperator;
    private final Job ingestJob;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final MeterRegistry meters;
    private final ApplicationEventPublisher events;
    private final JobRepository jobRepository;

    IngestService(InboundFileStore files, Pain013Precheck precheck, IngestRuns runs, ExceptionCases exceptionCases,
                  JobOperator jobOperator, Job pain013IngestJob, TransactionTemplate tx, Clock clock,
                  ApplicationEventPublisher events, MeterRegistry meters, JobRepository jobRepository) {
        this.jobRepository = jobRepository;
        this.meters = meters;
        this.events = events;
        this.files = files;
        this.precheck = precheck;
        this.runs = runs;
        this.exceptionCases = exceptionCases;
        this.jobOperator = jobOperator;
        this.ingestJob = pain013IngestJob;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * A file this service had already taken before it stopped (see {@link FileActInbox.Pending#recovered()}).
     * If its ingest had finished, this returns that outcome and registers nothing: the file is ours, not a
     * creditor's resend, so it is neither a duplicate nor an exception case. Otherwise it resumes like any file.
     */
    public IngestOutcome ingestRecovered(Path path) {
        Optional<InboundFileStore.Existing> existing = files.fileByFingerprint(Sha256.hex(path));
        if (existing.isPresent() && existing.get().status().isComplete()) {
            log.info("{} was already ingested as inbound file {} ({}) before the restart; archiving it",
                    path.getFileName(), existing.get().fileId(), existing.get().status());
            return new IngestOutcome(existing.get().fileId(), existing.get().status());
        }
        return ingest(path);
    }

    public IngestOutcome ingest(Path path) {
        String sha256 = Sha256.hex(path);
        Registration reg = register(path.getFileName().toString(), sha256);
        try (var trace = Trace.startIfAbsent();
             var ignored = MDC.putCloseable("fileId", String.valueOf(reg.fileId()))) {
            if (reg.duplicateOf() != null) {
                log.info("Inbound file {} is a byte-identical duplicate of file {}", reg.fileId(), reg.duplicateOf());
                return new IngestOutcome(reg.fileId(), InboundFileStatus.REJECTED_DUPLICATE);
            }
            if (reg.resuming() && files.isPaused(reg.fileId())) {
                log.debug("Inbound file {} is paused; left in PROCESSING until it is resumed", reg.fileId());
                return new IngestOutcome(reg.fileId(), InboundFileStatus.RECEIVED);
            }
            if (reg.resuming()) {
                log.info("Resuming incomplete ingest of file {}", reg.fileId());
            }
            IngestOutcome outcome = process(reg.fileId(), path, reg.resuming());
            meters.counter("rtp.files.ingested", "status", outcome.status().name()).increment();
            log.info("Inbound file {} ({}) finished as {}", reg.fileId(), path.getFileName(), outcome.status());
            return outcome;
        }
    }

    private record Registration(long fileId, Long duplicateOf, boolean resuming) {
    }

    private Registration register(String fileName, String sha256) {
        Optional<InboundFileStore.Existing> existing = files.fileByFingerprint(sha256);
        if (existing.isPresent() && !existing.get().status().isComplete()) {
            return new Registration(existing.get().fileId(), null, true);
        }
        try {
            return tx.execute(s -> {
                long fileId = files.insertFile(fileName, sha256, now());
                if (existing.isPresent()) {
                    markDuplicate(fileId, existing.get().fileId(), "Same content as inbound file " + existing.get().fileId());
                    return new Registration(fileId, existing.get().fileId(), false);
                }
                files.insertFingerprint(sha256, fileId);
                return new Registration(fileId, null, false);
            });
        } catch (DuplicateKeyException race) {
            // Another delivery of the same bytes registered between our read and insert.
            return register(fileName, sha256);
        }
    }

    private IngestOutcome process(long fileId, Path path, boolean resuming) {
        PrecheckResult pre = precheck.run(path);
        if (pre.isFatal()) {
            tx.executeWithoutResult(s -> {
                files.setStatus(fileId, InboundFileStatus.REJECTED_SCHEMA, pre.fatalError(), null);
                exceptionCases.openForFile(ExceptionCaseType.TERMINAL_ERROR, fileId, null, pre.fatalError());
            });
            return new IngestOutcome(fileId, InboundFileStatus.REJECTED_SCHEMA);
        }

        // A resumed file may have crashed before or after its Documents were stored.
        Map<Integer, IngestRuns.DocumentRef> documents = resuming ? files.documentsOf(fileId) : Map.of();
        if (documents.isEmpty()) {
            Optional<IngestOutcome> rejected = checkDuplicateMessages(fileId, pre.documents());
            if (rejected.isPresent()) {
                return rejected.get();
            }
            try {
                documents = tx.execute(s -> storeDocuments(fileId, pre.documents()));
            } catch (DuplicateKeyException race) {
                return checkDuplicateMessages(fileId, pre.documents())
                        .orElseThrow(() -> race);
            }
            if (documents == null) {
                return new IngestOutcome(fileId, InboundFileStatus.REJECTED_CONTROL_TOTALS);
            }
        }
        return load(fileId, path, pre, documents);
    }

    /** Rejects the file if any Document repeats a sender + MsgId already seen, here or earlier in the file. */
    private Optional<IngestOutcome> checkDuplicateMessages(long fileId, List<DocumentSummary> docs) {
        Set<String> seenInFile = new HashSet<>();
        for (DocumentSummary d : docs) {
            String key = d.initgPtyKey() + "/" + d.msgId();
            Optional<Long> earlier = files.fileHoldingDocument(d.initgPtyKey(), d.msgId());
            if (earlier.isPresent() || !seenInFile.add(key)) {
                Long duplicateOf = earlier.orElse(null);
                String reason = earlier.isPresent()
                        ? "MsgId " + d.msgId() + " from " + d.initgPtyKey() + " already received in inbound file " + duplicateOf
                        : "MsgId " + d.msgId() + " from " + d.initgPtyKey() + " appears twice in this file";
                tx.executeWithoutResult(s -> markDuplicate(fileId, duplicateOf, reason));
                return Optional.of(new IngestOutcome(fileId, InboundFileStatus.REJECTED_DUPLICATE));
            }
        }
        return Optional.empty();
    }

    /**
     * Stores every Document. If any has a control-totals mismatch, all of them are stored as
     * group-level RJCT (for the Phase 7 Status Report) and the file is rejected: returns null.
     */
    private Map<Integer, IngestRuns.DocumentRef> storeDocuments(long fileId, List<DocumentSummary> docs) {
        Optional<DocumentSummary> offender = docs.stream().filter(d -> d.controlTotalsMismatch().isPresent()).findFirst();
        Map<Integer, IngestRuns.DocumentRef> refs = new HashMap<>();
        for (DocumentSummary d : docs) {
            String code = null;
            String text = null;
            if (offender.isPresent()) {
                Optional<ControlTotalsMismatch> own = d.controlTotalsMismatch();
                code = own.map(ControlTotalsMismatch::reasonCode).orElse("NARR");
                text = own.map(ControlTotalsMismatch::text)
                        .orElse("File rejected: control totals of Document " + offender.get().msgId() + " do not match");
            }
            long id = files.insertDocument(fileId, d, code, text);
            refs.put(d.ordinal(), new IngestRuns.DocumentRef(id, d.msgId()));
        }
        if (offender.isPresent()) {
            String reason = "Document " + offender.get().msgId() + ": " + offender.get().controlTotalsMismatch().get().text();
            files.setStatus(fileId, InboundFileStatus.REJECTED_CONTROL_TOTALS, reason, null);
            log.warn("Inbound file {} rejected: {}", fileId, reason);
            return null;
        }
        return refs;
    }

    /**
     * A process killed mid-ingest (crash, kill -9, power loss) leaves its batch execution marked STARTED forever,
     * and Spring Batch refuses to restart a "running" job. {@link IngestRuns#start} has just proved no ingest of this
     * file runs in this JVM, and the poller is single-instance, so a STARTED execution here is dead: mark it FAILED,
     * and the start below restarts from its last committed chunk. Found by killing the service mid-file.
     */
    private void recoverAbandonedRun(long fileId, JobParameters params) {
        JobExecution last = jobRepository.getLastJobExecution(ingestJob.getName(), params);
        if (last != null && last.isRunning()) {
            log.warn("Ingest of file {} was interrupted (execution {} left {}); recovering it to resume from the last committed chunk",
                    fileId, last.getId(), last.getStatus());
            jobOperator.recover(last);
        }
    }

    private IngestOutcome load(long fileId, Path path, PrecheckResult pre, Map<Integer, IngestRuns.DocumentRef> documents) {
        JobParameters params = new JobParametersBuilder()
                .addLong(IngestJobConfig.PARAM_FILE_ID, fileId)
                .addString(IngestJobConfig.PARAM_PATH, path.toAbsolutePath().toString(), false)
                .toJobParameters();
        runs.start(new IngestRuns.Run(fileId, pre, documents));
        try {
            recoverAbandonedRun(fileId, params);
            if (files.isPaused(fileId)) {   // paused while the precheck ran: do not start the job
                log.info("Ingest of file {} paused before loading started", fileId);
                return new IngestOutcome(fileId, InboundFileStatus.RECEIVED);
            }
            JobExecution execution = jobOperator.start(ingestJob, params);
            if (execution.getStatus() == BatchStatus.STOPPED) {
                log.info("Ingest of file {} paused after {} RTPs; it resumes from there", fileId,
                        execution.getStepExecutions().stream().mapToLong(st -> st.getWriteCount()).sum());
                return new IngestOutcome(fileId, InboundFileStatus.RECEIVED);
            }
            if (execution.getStatus() != BatchStatus.COMPLETED) {
                log.error("Ingest job for file {} ended {}: {}", fileId, execution.getStatus(),
                        execution.getExitStatus().getExitDescription());
                return new IngestOutcome(fileId, InboundFileStatus.RECEIVED);
            }
        } catch (Exception e) {
            log.error("Ingest job for file {} could not run", fileId, e);
            return new IngestOutcome(fileId, InboundFileStatus.RECEIVED);
        } finally {
            runs.finish(fileId);
        }
        tx.executeWithoutResult(s -> files.setStatus(fileId, InboundFileStatus.ACCEPTED, null, null));
        events.publishEvent(new InboundFileLoaded(fileId));
        return new IngestOutcome(fileId, InboundFileStatus.ACCEPTED);
    }

    private void markDuplicate(long fileId, Long duplicateOf, String reason) {
        files.setStatus(fileId, InboundFileStatus.REJECTED_DUPLICATE, reason, duplicateOf);
        exceptionCases.openForFile(ExceptionCaseType.DUPLICATE_FILE, fileId, null, reason);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
