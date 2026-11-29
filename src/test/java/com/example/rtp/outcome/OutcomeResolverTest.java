package com.example.rtp.outcome;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.outcome.ResolvedOutcome.Level;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Status inheritance (plan rule 7): the nearest level that carries a status wins, PART never passes
 * down, and every entry is matched against the Payments of the original pain.001 or reported unmatched.
 */
class OutcomeResolverTest {

    // pain.001 MSG-1: PmtInf P1 holds A and B, PmtInf P2 holds C. EndToEndIds are the creditor's.
    static final List<PaymentRef> SENT = List.of(
            new PaymentRef("A", "P1", "E2E-A"),
            new PaymentRef("B", "P1", "E2E-B"),
            new PaymentRef("C", "P2", "E2E-C"));

    final OutcomeResolver resolver = new OutcomeResolver();

    @Test
    void groupLevelRejectWithNothingBelowRejectsEveryPayment() {
        var report = report(status("RJCT", "AM04"), List.of());

        assertThat(resolver.resolve(report, SENT)).containsExactlyInAnyOrder(
                matched("A", Level.GROUP, status("RJCT", "AM04")),
                matched("B", Level.GROUP, status("RJCT", "AM04")),
                matched("C", Level.GROUP, status("RJCT", "AM04")));
    }

    @Test
    void pmtInfStatusOverridesTheGroupForItsPayments() {
        var report = report(status("ACTC", null), List.of(
                new PmtInfReport("P1", status("RJCT", "AC04"), List.of())));

        assertThat(resolver.resolve(report, SENT)).containsExactlyInAnyOrder(
                matched("A", Level.PMT_INF, status("RJCT", "AC04")),
                matched("B", Level.PMT_INF, status("RJCT", "AC04")),
                matched("C", Level.GROUP, status("ACTC", null)));
    }

    @Test
    void transactionStatusOverridesItsPmtInf() {
        var report = report(StatusInfo.NONE, List.of(
                new PmtInfReport("P1", status("ACTC", null), List.of(tx("A", null, status("RJCT", "AC06"))))));

        assertThat(resolver.resolve(report, SENT)).containsExactlyInAnyOrder(
                matched("A", Level.TX, status("RJCT", "AC06")),
                matched("B", Level.PMT_INF, status("ACTC", null)));
    }

    @Test
    void partialPmtInfRejectLeavesUnlistedPaymentsAlone() {
        var report = report(status("PART", null), List.of(
                new PmtInfReport("P1", status("PART", null), List.of(tx("B", null, status("RJCT", "AM04"))))));

        assertThat(resolver.resolve(report, SENT)).containsExactly(matched("B", Level.TX, status("RJCT", "AM04")));
    }

    @Test
    void transactionWithoutItsOwnStatusInheritsFromThePmtInfThenTheGroup() {
        var fromPmtInf = report(status("ACTC", null), List.of(
                new PmtInfReport("P1", status("RJCT", "AM04"), List.of(tx("A", null, StatusInfo.NONE)))));
        var fromGroup = report(status("RJCT", "AM04"), List.of(
                new PmtInfReport("P1", StatusInfo.NONE, List.of(tx("A", null, StatusInfo.NONE)))));

        assertThat(resolver.resolve(fromPmtInf, SENT)).extracting(OutcomeResolverTest::summary)
                .contains("A PMT_INF RJCT", "B PMT_INF RJCT", "C GROUP ACTC");
        assertThat(resolver.resolve(fromGroup, SENT)).extracting(OutcomeResolverTest::summary)
                .as("B is in a listed PmtInf without a status, so the group status reaches it too")
                .containsExactlyInAnyOrder("A GROUP RJCT", "B GROUP RJCT", "C GROUP RJCT");
    }

    private static String summary(ResolvedOutcome o) {
        return o.payment().instrId() + " " + o.level() + " " + o.status().code();
    }

    @Test
    void transactionWithNoStatusAnywhereIsStillReported() {
        var report = report(StatusInfo.NONE, List.of(
                new PmtInfReport("P1", StatusInfo.NONE, List.of(tx("A", null, StatusInfo.NONE)))));

        assertThat(resolver.resolve(report, SENT)).containsExactly(matched("A", Level.TX, StatusInfo.NONE));
    }

    @Test
    void groupPartWithoutDetailSaysNothing() {
        assertThat(resolver.resolve(report(status("PART", null), List.of()), SENT)).isEmpty();
    }

    @Test
    void matchesByPmtInfAndEndToEndIdWhenOurInstrIdIsNotEchoed() {
        var report = report(StatusInfo.NONE, List.of(
                new PmtInfReport("P1", StatusInfo.NONE, List.of(tx(null, "E2E-B", status("ACSC", null))))));

        assertThat(resolver.resolve(report, SENT)).containsExactly(new ResolvedOutcome(
                SENT.get(1), Level.TX, "P1", null, "E2E-B", null, status("ACSC", null)));
    }

    @Test
    void unknownInstrIdUnknownPmtInfAndMismatchedReferencesAreUnmatched() {
        var report = report(StatusInfo.NONE, List.of(
                new PmtInfReport("P1", StatusInfo.NONE, List.of(
                        tx("NOT-OURS", null, status("ACSC", null)),
                        tx("C", null, status("ACSC", null)),           // ours, but sent in P2
                        tx("A", "E2E-B", status("ACSC", null)),        // InstrId and EndToEndId disagree
                        tx(null, "E2E-UNKNOWN", status("ACSC", null)))),
                new PmtInfReport("P9", status("RJCT", "AM04"), List.of())));

        List<ResolvedOutcome> out = resolver.resolve(report, SENT);

        assertThat(out).hasSize(5).allSatisfy(o -> assertThat(o.payment()).isNull());
        assertThat(out).extracting(ResolvedOutcome::orgnlPmtInfId).containsExactly("P1", "P1", "P1", "P1", "P9");
    }

    @Test
    void sameInstrIdTwiceInOneReportIsResolvedTwice() {
        var report = report(StatusInfo.NONE, List.of(new PmtInfReport("P1", StatusInfo.NONE, List.of(
                tx("A", null, status("ACSC", null)), tx("A", null, status("RJCT", "AM04"))))));

        assertThat(resolver.resolve(report, SENT)).extracting(o -> o.status().code()).containsExactly("ACSC", "RJCT");
    }

    private static Pain002Report report(StatusInfo group, List<PmtInfReport> pmtInfs) {
        return new Pain002Report("STS-1", "MSG-1", "pain.001.001.03", group, pmtInfs);
    }

    private static StatusInfo status(String code, String reason) {
        return new StatusInfo(code, reason, null);
    }

    private static TxReport tx(String instrId, String endToEndId, StatusInfo status) {
        return new TxReport(null, instrId, endToEndId, status);
    }

    private static ResolvedOutcome matched(String instrId, Level level, StatusInfo status) {
        PaymentRef ref = SENT.stream().filter(p -> p.instrId().equals(instrId)).findFirst().orElseThrow();
        boolean tx = level == Level.TX;
        return new ResolvedOutcome(ref, level, ref.pmtInfId(), tx ? instrId : null, null, null, status);
    }
}
