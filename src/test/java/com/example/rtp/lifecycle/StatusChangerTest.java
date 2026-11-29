package com.example.rtp.lifecycle;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_ACCEPTED_TECH;
import static com.example.rtp.lifecycle.RtpStatus.RECEIVED;
import static com.example.rtp.lifecycle.RtpStatus.RTP_ACCEPTED;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static com.example.rtp.lifecycle.RtpStatus.TIMED_OUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.rtp.testsupport.RtpFixtures;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({StatusChanger.class, RtpStateStore.class, LifecycleConfig.class, StatusChangerTest.FixedClock.class})
@RecordApplicationEvents
class StatusChangerTest {

    static final Instant NOW = Instant.parse("2026-11-28T10:15:30Z");

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired StatusChanger statusChanger;
    @Autowired RtpStateStore store;
    @Autowired JdbcClient jdbc;
    @Autowired ApplicationEvents events;

    RtpFixtures fixtures;

    @BeforeEach
    void setUp() {
        fixtures = new RtpFixtures(jdbc);
    }

    @Test
    void changesStatusAndRecordsHistory() {
        fixtures.rtp("INSTR-1", RECEIVED);

        RtpState result = statusChanger.change("INSTR-1", RTP_ACCEPTED, "DOC-MSG-1");

        assertThat(result).isEqualTo(RtpState.of(RTP_ACCEPTED));
        assertThat(fixtures.state("INSTR-1")).isEqualTo(RtpState.of(RTP_ACCEPTED));
        assertThat(fixtures.version("INSTR-1")).isEqualTo(1);
        assertThat(history("INSTR-1")).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("from_status", "RECEIVED");
            assertThat(row).containsEntry("to_status", "RTP_ACCEPTED");
            assertThat(row).containsEntry("source_msg_id", "DOC-MSG-1");
            assertThat(row.get("changed_at")).isEqualTo(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        });
    }

    @Test
    void invalidTransitionThrowsAndChangesNothing() {
        fixtures.rtp("INSTR-2", SETTLED);

        assertThatThrownBy(() -> statusChanger.change("INSTR-2", IN_PAIN001, "PAIN002-MSG"))
                .isInstanceOf(InvalidTransitionException.class);

        assertThat(fixtures.state("INSTR-2")).isEqualTo(RtpState.of(SETTLED));
        assertThat(fixtures.version("INSTR-2")).isZero();
        assertThat(history("INSTR-2")).isEmpty();
    }

    @Test
    void timingOutRemembersTheOriginAndALateOutcomeClearsIt() {
        fixtures.rtp("INSTR-3", PAYMENT_ACCEPTED_TECH);

        statusChanger.change("INSTR-3", TIMED_OUT, null);
        assertThat(fixtures.state("INSTR-3")).isEqualTo(RtpState.timedOut(PAYMENT_ACCEPTED_TECH));

        statusChanger.change("INSTR-3", SETTLED, "PAIN002-LATE");
        assertThat(fixtures.state("INSTR-3")).isEqualTo(RtpState.of(SETTLED));

        assertThat(history("INSTR-3"))
                .extracting(row -> row.get("from_status") + "->" + row.get("to_status"))
                .containsExactly("PAYMENT_ACCEPTED_TECH->TIMED_OUT", "TIMED_OUT->SETTLED");
    }

    @Test
    void unknownRtpIsReported() {
        assertThatThrownBy(() -> statusChanger.change("NO-SUCH", RTP_ACCEPTED, null))
                .isInstanceOf(RtpNotFoundException.class)
                .hasMessageContaining("NO-SUCH");
    }

    @Test
    void changeAllChangesEveryRtpInOneGoWithTheSameRules() {
        fixtures.rtp("BULK-1", RECEIVED);
        fixtures.rtp("BULK-2", RECEIVED);
        fixtures.rtp("BULK-3", PAYMENT_ACCEPTED_TECH);
        statusChanger.change("BULK-3", TIMED_OUT, null);

        statusChanger.changeAll(List.of(
                new StatusChanger.Change("BULK-1", RTP_ACCEPTED, "DOC-1"),
                new StatusChanger.Change("BULK-2", RtpStatus.RTP_REJECTED, "DOC-1"),
                new StatusChanger.Change("BULK-3", SETTLED, "PAIN002-LATE")));

        assertThat(fixtures.state("BULK-1")).isEqualTo(RtpState.of(RTP_ACCEPTED));
        assertThat(fixtures.state("BULK-2")).isEqualTo(RtpState.of(RtpStatus.RTP_REJECTED));
        assertThat(fixtures.state("BULK-3")).isEqualTo(RtpState.of(SETTLED));
        assertThat(fixtures.version("BULK-1")).isEqualTo(1);
        assertThat(history("BULK-1")).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("from_status", "RECEIVED").containsEntry("to_status", "RTP_ACCEPTED");
            assertThat(row).containsEntry("source_msg_id", "DOC-1");
        });
        assertThat(jdbc.sql("SELECT report_due FROM rtp WHERE instr_id = 'BULK-2'").query(Integer.class).single()).isEqualTo(1);
        assertThat(events.stream(RtpRecoveredFromTimeout.class))
                .contains(new RtpRecoveredFromTimeout("BULK-3", PAYMENT_ACCEPTED_TECH, SETTLED, "PAIN002-LATE"));
    }

    @Test
    void changeAllChecksEveryTransitionBeforeWritingAny() {
        fixtures.rtp("BULK-4", RECEIVED);
        fixtures.rtp("BULK-5", SETTLED);

        assertThatThrownBy(() -> statusChanger.changeAll(List.of(
                new StatusChanger.Change("BULK-4", RTP_ACCEPTED, "DOC-2"),
                new StatusChanger.Change("BULK-5", IN_PAIN001, "DOC-2"))))
                .isInstanceOf(InvalidTransitionException.class);

        assertThat(fixtures.state("BULK-4")).isEqualTo(RtpState.of(RECEIVED));   // the valid one was not written either
        assertThat(history("BULK-4")).isEmpty();
    }

    @Test
    void changeAllRefusesUnknownAndRepeatedRtps() {
        fixtures.rtp("BULK-6", RECEIVED);
        assertThatThrownBy(() -> statusChanger.changeAll(List.of(
                new StatusChanger.Change("BULK-6", RTP_ACCEPTED, null), new StatusChanger.Change("NO-SUCH", RTP_ACCEPTED, null))))
                .isInstanceOf(RtpNotFoundException.class).hasMessageContaining("NO-SUCH");
        assertThatThrownBy(() -> statusChanger.changeAll(List.of(
                new StatusChanger.Change("BULK-6", RTP_ACCEPTED, null), new StatusChanger.Change("BULK-6", RTP_ACCEPTED, null))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aBatchedWriteReportsTheRowsThatMovedOn() {
        fixtures.rtp("BULK-7", RECEIVED);
        fixtures.rtp("BULK-8", RECEIVED);
        Map<String, RtpStateStore.Versioned> loaded = store.loadAll(List.of("BULK-7", "BULK-8"));
        jdbc.sql("UPDATE rtp SET version = version + 1 WHERE instr_id = 'BULK-8'").update();   // someone else got there

        List<String> lost = store.compareAndSetAll(List.of(
                new RtpStateStore.Write(loaded.get("BULK-7"), RtpState.of(RTP_ACCEPTED), null, null, null, null),
                new RtpStateStore.Write(loaded.get("BULK-8"), RtpState.of(RTP_ACCEPTED), null, null, null, null)), NOW);

        assertThat(lost).containsExactly("BULK-8");
        assertThat(fixtures.state("BULK-8")).isEqualTo(RtpState.of(RECEIVED));
    }

    @Test
    void staleVersionLosesTheOptimisticWrite() {
        fixtures.rtp("INSTR-4", RECEIVED);
        RtpStateStore.Versioned loaded = store.load("INSTR-4").orElseThrow();
        jdbc.sql("UPDATE rtp SET version = version + 1 WHERE instr_id = 'INSTR-4'").update();

        boolean written = store.compareAndSet(loaded, RtpState.of(RTP_ACCEPTED), null, NOW);

        assertThat(written).isFalse();
        assertThat(fixtures.state("INSTR-4")).isEqualTo(RtpState.of(RECEIVED));
    }

    @Test
    void eachChangeStoresTheDeadlineOfTheNewStatus() {
        fixtures.rtp("INSTR-5", RECEIVED);

        statusChanger.change("INSTR-5", RTP_ACCEPTED, null);
        assertThat(deadline("INSTR-5")).isEqualTo(LocalDateTime.ofInstant(NOW.plusSeconds(15 * 60), ZoneOffset.UTC));

        statusChanger.change("INSTR-5", IN_PAIN001, "PAIN001-1");
        assertThat(deadline("INSTR-5")).isEqualTo(LocalDateTime.ofInstant(NOW.plusSeconds(2 * 3600), ZoneOffset.UTC));

        statusChanger.change("INSTR-5", PAYMENT_ACCEPTED_TECH, "PAIN002-1");
        // Fixture execution date Monday 30 Nov 2026: deadline is the end of Tuesday 1 Dec in Brussels.
        assertThat(deadline("INSTR-5")).isEqualTo(LocalDateTime.of(2026, 12, 1, 23, 0));

        statusChanger.change("INSTR-5", SETTLED, "PAIN002-2");
        assertThat(deadline("INSTR-5")).isNull();
    }

    @Test
    void anOverdueRtpTimesOutOnce() {
        fixtures.rtp("INSTR-6", IN_PAIN001);
        jdbc.sql("UPDATE rtp SET status_deadline = :d WHERE instr_id = 'INSTR-6'")
                .param("d", LocalDateTime.ofInstant(NOW.minusSeconds(1), ZoneOffset.UTC)).update();

        assertThat(statusChanger.timeOutIfOverdue("INSTR-6")).contains(RtpState.of(IN_PAIN001));
        assertThat(fixtures.state("INSTR-6")).isEqualTo(RtpState.timedOut(IN_PAIN001));
        assertThat(deadline("INSTR-6")).isNull();
        assertThat(history("INSTR-6")).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("to_status", "TIMED_OUT");
            assertThat(row).containsEntry("source_msg_id", StatusChanger.SLA_SOURCE);
        });

        assertThat(statusChanger.timeOutIfOverdue("INSTR-6")).as("already timed out").isEmpty();
    }

    @Test
    void anRtpThatMovedOnBeforeItsDeadlineIsLeftAlone() {
        fixtures.rtp("INSTR-7", IN_PAIN001);
        jdbc.sql("UPDATE rtp SET status_deadline = :d WHERE instr_id = 'INSTR-7'")
                .param("d", LocalDateTime.ofInstant(NOW.plusSeconds(1), ZoneOffset.UTC)).update();
        fixtures.rtp("INSTR-8", SETTLED);

        assertThat(statusChanger.timeOutIfOverdue("INSTR-7")).isEmpty();
        assertThat(statusChanger.timeOutIfOverdue("INSTR-8")).isEmpty();
        assertThat(fixtures.state("INSTR-7")).isEqualTo(RtpState.of(IN_PAIN001));
    }

    @Test
    void leavingTimedOutIsAnnounced() {
        fixtures.rtp("INSTR-9", RtpState.timedOut(IN_PAIN001));

        statusChanger.change("INSTR-9", SETTLED, "PAIN002-LATE");

        assertThat(events.stream(RtpRecoveredFromTimeout.class))
                .containsExactly(new RtpRecoveredFromTimeout("INSTR-9", IN_PAIN001, SETTLED, "PAIN002-LATE"));
    }

    private LocalDateTime deadline(String instrId) {
        return jdbc.sql("SELECT status_deadline FROM rtp WHERE instr_id = :id").param("id", instrId)
                .query(LocalDateTime.class).optional().orElse(null);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void refusesToRunOutsideTheCallersTransaction() {
        // The status change must commit atomically with the caller's outbox write (rule 5).
        assertThatThrownBy(() -> statusChanger.change("ANY", RTP_ACCEPTED, null))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private List<Map<String, Object>> history(String instrId) {
        return jdbc.sql("""
                        SELECT from_status, to_status, source_msg_id, changed_at
                        FROM status_history WHERE instr_id = :id ORDER BY id""")
                .param("id", instrId)
                .query()
                .listOfRows()
                .stream()
                .map(StatusChangerTest::lowerCaseKeys)
                .toList();
    }

    private static Map<String, Object> lowerCaseKeys(Map<String, Object> row) {
        Map<String, Object> out = new java.util.HashMap<>();
        row.forEach((k, v) -> out.put(k.toLowerCase(), v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : v));
        return out;
    }
}
