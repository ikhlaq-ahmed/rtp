package com.example.rtp.exception;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_ACCEPTED_TECH;
import static com.example.rtp.lifecycle.RtpStatus.RTP_ACCEPTED;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.ingest.IngestOutcome;
import com.example.rtp.ingest.IngestService;
import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.outcome.OutcomeService;
import com.example.rtp.payment.PaymentService;
import com.example.rtp.testsupport.MutableClock;
import com.example.rtp.testsupport.Pain002Xml;
import com.example.rtp.testsupport.Pain013Xml;
import com.example.rtp.testsupport.RtpFixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;

/** Timeout and late recovery (ADR-0002): the SLA sweeper, its exception cases, and what closes them. */
@SpringBootTest(properties = "rtp.payment.auto=false")
class TimeoutSweeperTest {

    static final Instant T0 = Instant.parse("2026-11-28T09:00:00Z");
    static final MutableClock CLOCK = new MutableClock(T0);

    @TestBean
    Clock clock;

    static Clock clock() {
        return CLOCK;
    }

    @TempDir Path dir;

    @Autowired TimeoutSweeper sweeper;
    @Autowired IngestService ingest;
    @Autowired PaymentService payments;
    @Autowired OutcomeService outcomes;
    @Autowired JdbcClient jdbc;

    RtpFixtures fixtures;

    @BeforeEach
    void setUp() {
        CLOCK.set(T0);
        fixtures = new RtpFixtures(jdbc);
    }

    @Test
    void acceptedRtpsNotInAPain001Within15MinutesTimeOutAndRecoverWhenItIsBuilt() throws Exception {
        List<String> ids = ingestAccepted(2);

        CLOCK.set(T0.plus(Duration.ofMinutes(14)));
        sweeper.sweep();
        assertThat(ids).allSatisfy(id -> assertThat(fixtures.state(id)).isEqualTo(RtpState.of(RTP_ACCEPTED)));

        CLOCK.set(T0.plus(Duration.ofMinutes(16)));
        sweeper.sweep();
        sweeper.sweep();
        assertThat(ids).allSatisfy(id -> {
            assertThat(fixtures.state(id)).isEqualTo(RtpState.timedOut(RTP_ACCEPTED));
            assertThat(cases(id)).as("one case, however often the sweeper runs").containsExactly("TIMED_OUT open");
        });

        payments.buildPayments();

        assertThat(ids).allSatisfy(id -> {
            assertThat(fixtures.state(id)).isEqualTo(RtpState.of(IN_PAIN001));
            assertThat(cases(id)).containsExactly("TIMED_OUT closed");
            assertThat(resolution(id)).contains("TIMED_OUT (from RTP_ACCEPTED) -> IN_PAIN001");
        });
    }

    @Test
    void paymentWithoutPain002Within2HoursTimesOutAndALateSettlementClosesTheCase() {
        String run = "T" + UUID.randomUUID().toString().substring(0, 8);
        String id = run + "-A";
        fixtures.rtpInPayment(id, RtpState.of(IN_PAIN001), run + "-MSG", run + "-P1");
        deadline(id, T0.plus(Duration.ofHours(2)));

        CLOCK.set(T0.plus(Duration.ofHours(2)));
        sweeper.sweep();
        assertThat(fixtures.state(id)).isEqualTo(RtpState.timedOut(IN_PAIN001));
        assertThat(cases(id)).containsExactly("TIMED_OUT open");
        assertThat(jdbc.sql("SELECT source_msg_id FROM status_history WHERE instr_id = :id AND to_status = 'TIMED_OUT'")
                .param("id", id).query(String.class).single()).isEqualTo("SLA");

        outcomes.receive(Pain002Xml.report(run + "-S1", run + "-MSG").pmtInf(run + "-P1").tx(id, "ACSC").done().xml());

        assertThat(fixtures.state(id)).isEqualTo(RtpState.of(SETTLED));
        assertThat(cases(id)).containsExactly("TIMED_OUT closed");
        assertThat(resolution(id)).contains("-> SETTLED by " + run + "-S1");
    }

    @Test
    void nothingBeforeItsDeadlineAndNothingFinalIsTouched() {
        String run = "T" + UUID.randomUUID().toString().substring(0, 8);
        fixtures.rtpInPayment(run + "-A", RtpState.of(PAYMENT_ACCEPTED_TECH), run + "-MSG", run + "-P1");
        deadline(run + "-A", T0.plus(Duration.ofDays(1)));
        fixtures.rtpInPayment(run + "-B", RtpState.of(SETTLED), run + "-MSG", run + "-P1");
        deadline(run + "-B", T0.minus(Duration.ofDays(1))); // can't normally happen; the sweeper must still not touch it

        sweeper.sweep();

        assertThat(fixtures.state(run + "-A")).isEqualTo(RtpState.of(PAYMENT_ACCEPTED_TECH));
        assertThat(fixtures.state(run + "-B")).isEqualTo(RtpState.of(SETTLED));
        assertThat(cases(run + "-A")).isEmpty();
        assertThat(cases(run + "-B")).isEmpty();
    }

    private List<String> ingestAccepted(int count) throws Exception {
        String msgId = "SLA-" + UUID.randomUUID().toString().substring(0, 8);
        Path file = dir.resolve(msgId + ".xml");
        Files.writeString(file, Pain013Xml.document(msgId).withTransactions(count).xml());
        IngestOutcome outcome = ingest.ingest(file);
        return jdbc.sql("""
                        SELECT r.instr_id FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f ORDER BY r.doc_seq""")
                .param("f", outcome.fileId()).query(String.class).list();
    }

    private void deadline(String instrId, Instant at) {
        jdbc.sql("UPDATE rtp SET status_deadline = :d WHERE instr_id = :id")
                .param("d", LocalDateTime.ofInstant(at, ZoneOffset.UTC)).param("id", instrId).update();
    }

    private List<String> cases(String instrId) {
        return jdbc.sql("SELECT case_type, closed_at FROM exception_case WHERE instr_id = :id ORDER BY id")
                .param("id", instrId)
                .query((rs, i) -> rs.getString(1) + (rs.getTimestamp(2) == null ? " open" : " closed")).list();
    }

    private String resolution(String instrId) {
        return jdbc.sql("SELECT resolution FROM exception_case WHERE instr_id = :id").param("id", instrId)
                .query(String.class).single();
    }
}
