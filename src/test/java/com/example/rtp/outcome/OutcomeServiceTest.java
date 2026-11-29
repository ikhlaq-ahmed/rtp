package com.example.rtp.outcome;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_ACCEPTED_TECH;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_REJECTED;
import static com.example.rtp.lifecycle.RtpStatus.RTP_ACCEPTED;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.outcome.Pain002Receipt.Disposition;
import com.example.rtp.testsupport.Pain002Xml;
import com.example.rtp.testsupport.RtpFixtures;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/** Applying pain.002 against Payments in the database: plan rule 7, ADR-0002 and ADR-0004. */
@SpringBootTest
@RecordApplicationEvents
class OutcomeServiceTest {

    @Autowired OutcomeService outcomes;
    @Autowired JdbcClient jdbc;
    @Autowired ApplicationEvents events;

    RtpFixtures fixtures;
    String run;
    String pain001;
    String a;
    String b;
    String c;

    /** pain.001 {run}-MSG: PmtInf {run}-P1 holds A and B, {run}-P2 holds C; all IN_PAIN001. */
    @BeforeEach
    void sentPain001() {
        fixtures = new RtpFixtures(jdbc);
        run = "O" + UUID.randomUUID().toString().substring(0, 8);
        pain001 = run + "-MSG";
        a = run + "-A";
        b = run + "-B";
        c = run + "-C";
        fixtures.rtpInPayment(a, RtpState.of(IN_PAIN001), pain001, p1());
        fixtures.rtpInPayment(b, RtpState.of(IN_PAIN001), pain001, p1());
        fixtures.rtpInPayment(c, RtpState.of(IN_PAIN001), pain001, p2());
    }

    @Test
    void groupLevelRejectRejectsEveryPaymentWithTheGroupReason() {
        Pain002Receipt r = outcomes.receive(report("S1").groupStatus("RJCT", "AM04").xml());

        assertThat(r.disposition()).isEqualTo(Disposition.PROCESSED);
        assertThat(r.count(OutcomeResult.APPLIED)).isEqualTo(3);
        for (String id : List.of(a, b, c)) {
            assertThat(fixtures.state(id)).isEqualTo(RtpState.of(PAYMENT_REJECTED));
            assertThat(reasonCode(id)).isEqualTo("AM04");
        }
        assertThat(messageResult(msg("S1"))).isEqualTo("APPLIED");
        assertThat(events.stream(PaymentOutcomesApplied.class))
                .containsExactly(new PaymentOutcomesApplied(msg("S1"), pain001, 3));
    }

    @Test
    void partialPmtInfRejectTouchesOnlyWhatItNames() {
        outcomes.receive(report("S1").groupStatus("PART")
                .pmtInf(p1()).status("PART").tx(a, "RJCT", "AC04").done()
                .pmtInf(p2()).status("ACTC").done()
                .xml());

        assertThat(fixtures.state(a)).isEqualTo(RtpState.of(PAYMENT_REJECTED));
        assertThat(fixtures.state(b)).as("not listed under a PART PmtInf").isEqualTo(RtpState.of(IN_PAIN001));
        assertThat(fixtures.state(c)).isEqualTo(RtpState.of(PAYMENT_ACCEPTED_TECH));
        assertThat(reasonCode(a)).isEqualTo("AC04");
        assertThat(itemLevels(msg("S1"))).containsExactlyInAnyOrder(a + " TX APPLIED", c + " PMT_INF APPLIED");
    }

    @Test
    void duplicatePain002ChangesNothing() {
        String xml = report("S1").groupStatus("ACTC").xml();
        outcomes.receive(xml);
        int history = historyRows();

        Pain002Receipt again = outcomes.receive(xml);

        assertThat(again.disposition()).isEqualTo(Disposition.DUPLICATE);
        assertThat(historyRows()).isEqualTo(history);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM payment_outcome WHERE pain002_msg_id = :m")
                .param("m", msg("S1")).query(Integer.class).single()).isEqualTo(3);
    }

    @Test
    void severalPain002ForOnePain001MoveThePaymentForwardEachTime() {
        outcomes.receive(report("S1").pmtInf(p1()).tx(a, "ACTC").done().xml());
        outcomes.receive(report("S2").pmtInf(p1()).tx(a, "ACSC").done().xml());

        assertThat(fixtures.state(a)).isEqualTo(RtpState.of(SETTLED));
        assertThat(jdbc.sql("""
                        SELECT from_status, to_status, source_msg_id FROM status_history
                        WHERE instr_id = :id AND from_status IS NOT NULL ORDER BY id""")
                .param("id", a).query((rs, i) -> rs.getString(1) + ">" + rs.getString(2) + "@" + rs.getString(3)).list())
                .containsExactly("IN_PAIN001>PAYMENT_ACCEPTED_TECH@" + msg("S1"), "PAYMENT_ACCEPTED_TECH>SETTLED@" + msg("S2"));
    }

    @Test
    void acscBeforeActcSettlesAndTheLateActcIsStale() {
        outcomes.receive(report("S1").pmtInf(p1()).tx(a, "ACSC").done().xml());
        Pain002Receipt late = outcomes.receive(report("S2").pmtInf(p1()).tx(a, "ACTC").done().xml());

        assertThat(fixtures.state(a)).isEqualTo(RtpState.of(SETTLED));
        assertThat(late.items()).isEqualTo(Map.of(OutcomeResult.SUPERSEDED, 1));
        assertThat(messageResult(msg("S2"))).isEqualTo("SUPERSEDED");
        assertThat(casesFor(msg("S2"))).as("a Stale Outcome is not an exception").isEmpty();
    }

    @Test
    void rejectAfterSettlementIsAConflictAndTheStatusIsKept() {
        outcomes.receive(report("S1").pmtInf(p1()).tx(a, "ACSC").done().xml());
        Pain002Receipt r = outcomes.receive(report("S2").pmtInf(p1()).tx(a, "RJCT", "AM04").done().xml());

        assertThat(fixtures.state(a)).isEqualTo(RtpState.of(SETTLED));
        assertThat(r.items()).isEqualTo(Map.of(OutcomeResult.CONFLICT, 1));
        assertThat(messageResult(msg("S2"))).isEqualTo("CONFLICT");
        assertThat(jdbc.sql("SELECT case_type, instr_id FROM exception_case WHERE source_msg_id = :m")
                .param("m", msg("S2")).query((rs, i) -> rs.getString(1) + " " + rs.getString(2)).list())
                .containsExactly("CONFLICTING_OUTCOME " + a);
    }

    @Test
    void timedOutPaymentRecoversOnALatePain002() {
        String late = run + "-T";
        fixtures.rtpInPayment(late, RtpState.timedOut(IN_PAIN001), pain001, p2());

        outcomes.receive(report("S1").pmtInf(p2()).tx(late, "ACSC").done().xml());

        assertThat(fixtures.state(late)).isEqualTo(RtpState.of(SETTLED));
    }

    @Test
    void matchesOnPmtInfAndEndToEndIdWhenInstrIdIsMissing() {
        // RtpFixtures uses the InstrId as EndToEndId.
        outcomes.receive(report("S1").pmtInf(p1())
                .tx(new Pain002Xml.Tx(null, null, b, "ACSC", null, null)).done().xml());

        assertThat(fixtures.state(b)).isEqualTo(RtpState.of(SETTLED));
    }

    @Test
    void pendingAndReceivedReportNothingNew() {
        Pain002Receipt r = outcomes.receive(report("S1").groupStatus("RCVD").pmtInf(p1()).tx(a, "PDNG").done().xml());

        assertThat(r.items()).isEqualTo(Map.of(OutcomeResult.NO_CHANGE, 3));
        assertThat(fixtures.state(a)).isEqualTo(RtpState.of(IN_PAIN001));
        assertThat(messageResult(msg("S1"))).isEqualTo("NO_CHANGE");
    }

    @Test
    void unknownPain001IsUnmatched() {
        Pain002Receipt r = outcomes.receive(Pain002Xml.report(msg("S1"), run + "-NOT-OURS").groupStatus("ACSC").xml());

        assertThat(r.disposition()).isEqualTo(Disposition.UNMATCHED);
        assertThat(messageResult(msg("S1"))).isEqualTo("UNMATCHED");
        assertThat(casesFor(msg("S1"))).containsExactly("UNMATCHED_PAIN002");
        assertThat(events.stream(PaymentOutcomesApplied.class)).isEmpty();
    }

    @Test
    void unmatchedEntriesAreRecordedAndTheRestStillApplies() {
        Pain002Receipt r = outcomes.receive(report("S1")
                .pmtInf(p1()).tx(a, "ACSC").tx(run + "-GHOST", "ACSC").done()
                .pmtInf(run + "-P9").status("RJCT").done()
                .xml());

        assertThat(fixtures.state(a)).isEqualTo(RtpState.of(SETTLED));
        assertThat(r.items()).isEqualTo(Map.of(OutcomeResult.APPLIED, 1, OutcomeResult.UNMATCHED, 2));
        assertThat(messageResult(msg("S1"))).isEqualTo("UNMATCHED");
        assertThat(casesFor(msg("S1"))).as("one case per message, listing every unmatched entry")
                .containsExactly("UNMATCHED_PAIN002");
        assertThat(jdbc.sql("SELECT detail FROM exception_case WHERE source_msg_id = :m").param("m", msg("S1"))
                .query(String.class).single()).contains(run + "-GHOST", run + "-P9");
    }

    @Test
    void invalidMessageOpensATerminalCase() {
        Pain002Receipt r = outcomes.receive(report("S1").groupStatus("BOGUS").xml());

        assertThat(r.disposition()).isEqualTo(Disposition.INVALID);
        assertThat(casesFor(msg("S1"))).containsExactly("TERMINAL_ERROR");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbound_pain002 WHERE msg_id = :m").param("m", msg("S1"))
                .query(Integer.class).single()).isZero();
    }

    @Test
    void anImpossibleTransitionFailsTheWholeMessageAndChangesNothing() {
        String odd = run + "-X";
        fixtures.rtpInPayment(odd, RtpState.of(RTP_ACCEPTED), pain001, p2()); // linked but never moved: a bug upstream

        Pain002Receipt r = outcomes.receive(report("S1").groupStatus("ACSC").xml());

        assertThat(r.disposition()).isEqualTo(Disposition.FAILED);
        assertThat(messageResult(msg("S1"))).isEqualTo("FAILED");
        assertThat(casesFor(msg("S1"))).containsExactly("TERMINAL_ERROR");
        assertThat(List.of(a, b, c)).allSatisfy(id -> assertThat(fixtures.state(id)).isEqualTo(RtpState.of(IN_PAIN001)));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM payment_outcome WHERE pain002_msg_id = :m").param("m", msg("S1"))
                .query(Integer.class).single()).isZero();
        assertThat(outcomes.receive(report("S1").groupStatus("ACSC").xml()).disposition())
                .as("redelivery of a FAILED message is a duplicate").isEqualTo(Disposition.DUPLICATE);
    }

    private Pain002Xml report(String suffix) {
        return Pain002Xml.report(msg(suffix), pain001);
    }

    private String msg(String suffix) {
        return run + "-" + suffix;
    }

    private String p1() {
        return run + "-P1";
    }

    private String p2() {
        return run + "-P2";
    }

    private String reasonCode(String instrId) {
        return jdbc.sql("SELECT status_reason_code FROM rtp WHERE instr_id = :id").param("id", instrId)
                .query(String.class).single();
    }

    private String messageResult(String msgId) {
        return jdbc.sql("SELECT result FROM inbound_pain002 WHERE msg_id = :m").param("m", msgId)
                .query(String.class).single();
    }

    private List<String> casesFor(String msgId) {
        return jdbc.sql("SELECT case_type FROM exception_case WHERE source_msg_id = :m").param("m", msgId)
                .query(String.class).list();
    }

    private List<String> itemLevels(String msgId) {
        return jdbc.sql("SELECT instr_id, status_level, result FROM payment_outcome WHERE pain002_msg_id = :m")
                .param("m", msgId)
                .query((rs, i) -> rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3)).list();
    }

    private int historyRows() {
        return jdbc.sql("SELECT COUNT(*) FROM status_history WHERE instr_id IN (:ids)").param("ids", List.of(a, b, c))
                .query(Integer.class).single();
    }
}
