package com.example.rtp.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps the outbox small. Once a day, published rows older than rtp.housekeeping.outbox-retention (30 days for
 * now) are copied to outbox_archive and deleted from the outbox, in batches, each batch in one transaction.
 * <ul>
 *   <li>Never touched: unsent rows (still to publish) and failed rows (the outbound dead-letter store, ADR-0012).</li>
 *   <li>The archive keeps every sent message for the inspection API and audit. Its own retention is a compliance
 *       decision still to be made, so nothing deletes from it yet.</li>
 *   <li>rtp.housekeeping.outbox-archive=false deletes without the copy, once a copy is kept elsewhere.</li>
 * </ul>
 */
@Component
public class OutboxHousekeeping {

    private static final Logger log = LoggerFactory.getLogger(OutboxHousekeeping.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Duration retention;
    private final boolean archive;
    private final int batchSize;

    OutboxHousekeeping(JdbcClient jdbc, TransactionTemplate tx, Clock clock, MeterRegistry meters,
                       @Value("${rtp.housekeeping.outbox-retention:P30D}") Duration retention,
                       @Value("${rtp.housekeeping.outbox-archive:true}") boolean archive,
                       @Value("${rtp.housekeeping.batch-size:1000}") int batchSize) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.meters = meters;
        this.retention = retention;
        this.archive = archive;
        this.batchSize = batchSize;
    }

    @Scheduled(cron = "${rtp.housekeeping.cron:0 30 2 * * *}", zone = "UTC")
    void scheduled() {
        try {
            purge();
        } catch (RuntimeException e) {
            log.error("Outbox housekeeping failed; the next run tries again", e);
        }
    }

    /** Archives and removes published rows past retention. Returns how many rows left the outbox. */
    public int purge() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime cutoff = now.minus(retention);
        int total = 0;
        while (true) {
            Integer moved = tx.execute(status -> {
                List<Long> ids = jdbc.sql("""
                                SELECT id FROM outbox WHERE published_at IS NOT NULL AND published_at < :cutoff AND failed_at IS NULL
                                ORDER BY id OFFSET 0 ROWS FETCH NEXT :n ROWS ONLY""")
                        .param("cutoff", cutoff).param("n", batchSize)
                        .query(Long.class).list();
                if (ids.isEmpty()) {
                    return 0;
                }
                if (archive) {
                    jdbc.sql("""
                                    INSERT INTO outbox_archive (id, destination, message_type, message_key, payload, headers,
                                                                created_at, published_at, attempts, archived_at)
                                    SELECT id, destination, message_type, message_key, payload, headers,
                                           created_at, published_at, attempts, :now
                                    FROM outbox WHERE id IN (:ids)""")
                            .param("now", now).param("ids", ids).update();
                }
                return jdbc.sql("DELETE FROM outbox WHERE id IN (:ids)").param("ids", ids).update();
            });
            total += moved;
            if (moved < batchSize) {
                break;
            }
        }
        if (total > 0) {
            meters.counter("rtp.outbox.housekept", "archived", String.valueOf(archive)).increment(total);
            log.info("Outbox housekeeping: {} published rows older than {} {}", total, retention,
                    archive ? "moved to outbox_archive" : "deleted");
        }
        return total;
    }
}
