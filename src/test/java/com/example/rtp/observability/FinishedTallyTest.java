package com.example.rtp.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.testsupport.MutableClock;
import com.example.rtp.testsupport.RtpFixtures;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Final-status totals grow from status_history alone, in bounded ranges, and wait out the commit lag. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class FinishedTallyTest {

    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate tx;

    MutableClock clock = new MutableClock(Instant.parse("2026-11-29T09:00:00Z"));
    RtpFixtures fixtures;

    @BeforeEach
    void setUp() {
        fixtures = new RtpFixtures(jdbc);
        jdbc.sql("UPDATE rtp_tally SET tally = 0").update();
        jdbc.sql("UPDATE rtp_tally SET tally = COALESCE((SELECT MAX(id) FROM status_history), 0) WHERE name = 'watermark'").update();
    }

    @Test
    void addsOnlyFinalStatusesWrittenSinceLastTime() {
        FinishedTally tally = new FinishedTally(jdbc, tx, clock, Duration.ZERO, 2);   // ranges of 2 ids per call
        String a = rtp(RtpStatus.SETTLED);
        rtp(RtpStatus.SETTLED);
        rtp(RtpStatus.RTP_REJECTED);
        rtp(RtpStatus.IN_PAIN001);
        history(a, RtpStatus.IN_PAIN001, RtpStatus.PAYMENT_ACCEPTED_TECH);        // not final: not counted

        long counted = 0;
        for (int i = 0; i < 5; i++) {
            counted += tally.advance();
        }

        assertThat(counted).isEqualTo(3);
        assertThat(tally.totals()).containsEntry(RtpStatus.SETTLED, 2L).containsEntry(RtpStatus.RTP_REJECTED, 1L)
                .containsEntry(RtpStatus.PAYMENT_REJECTED, 0L).doesNotContainKey(RtpStatus.IN_PAIN001);
        assertThat(tally.advance()).isZero();                                       // nothing new: nothing added
    }

    @Test
    void waitsUntilRowsAreOlderThanTheLag() {
        FinishedTally tally = new FinishedTally(jdbc, tx, clock, Duration.ofMinutes(2), 200_000);
        rtp(RtpStatus.SETTLED);

        assertThat(tally.advance()).isZero();                                       // could still have a gap below it
        clock.advance(Duration.ofMinutes(1));
        assertThat(tally.advance()).isZero();
        clock.advance(Duration.ofMinutes(1));
        assertThat(tally.advance()).isEqualTo(1);
        assertThat(tally.totals()).containsEntry(RtpStatus.SETTLED, 1L);
    }

    @Test
    void recountRebuildsFromTheRtpTable() {
        FinishedTally tally = new FinishedTally(jdbc, tx, clock, Duration.ZERO, 200_000);
        rtp(RtpStatus.PAYMENT_REJECTED);
        jdbc.sql("UPDATE rtp_tally SET tally = 999 WHERE name = 'SETTLED'").update();   // drifted

        tally.recount();

        long settled = jdbc.sql("SELECT COUNT(*) FROM rtp WHERE current_status = 'SETTLED'").query(Long.class).single();
        long rejected = jdbc.sql("SELECT COUNT(*) FROM rtp WHERE current_status = 'PAYMENT_REJECTED'").query(Long.class).single();
        assertThat(tally.totals()).containsEntry(RtpStatus.SETTLED, settled).containsEntry(RtpStatus.PAYMENT_REJECTED, rejected);
        assertThat(tally.advance()).isZero();                                       // the recount covered everything so far
    }

    /** An RTP in {@code status}, with the history row that put it there. */
    private String rtp(RtpStatus status) {
        String id = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        fixtures.rtp(id, status);
        history(id, RtpStatus.RECEIVED, status);
        return id;
    }

    private void history(String instrId, RtpStatus from, RtpStatus to) {
        jdbc.sql("""
                        INSERT INTO status_history (instr_id, from_status, to_status, source_msg_id, changed_at)
                        VALUES (:i, :f, :t, 'TEST', :at)""")
                .param("i", instrId).param("f", from.name()).param("t", to.name())
                .param("at", LocalDateTime.of(2026, 11, 29, 9, 0)).update();
    }
}
