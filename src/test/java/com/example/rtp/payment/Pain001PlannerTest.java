package com.example.rtp.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class Pain001PlannerTest {

    static final LocalDate D1 = LocalDate.of(2026, 11, 30);
    static final LocalDate D2 = LocalDate.of(2026, 12, 1);
    static final String DEBTOR_A = "DE89370400440532013000";
    static final String DEBTOR_B = "DE02120300000000202051";

    @Test
    void groupsByDebtorAccountExecutionDateServiceLevelAndLocalInstrument() {
        List<PaymentLine> lines = List.of(
                line("1", DEBTOR_A, D1, "SEPA", null),
                line("2", DEBTOR_B, D1, "SEPA", null),
                line("3", DEBTOR_A, D2, "SEPA", null),
                line("4", DEBTOR_A, D1, "SEPA", "INST"),
                line("5", DEBTOR_A, D1, "SEPA", null));

        List<PlannedFile> files = planner(1000).plan(lines);

        assertThat(files).singleElement().satisfies(f -> {
            assertThat(f.pmtInfs()).hasSize(4);
            assertThat(f.pmtInfs()).allSatisfy(p ->
                    assertThat(p.lines()).extracting(PaymentLine::key).containsOnly(p.key()));
            assertThat(f.nbOfTxs()).isEqualTo(5);
        });
        PlannedPmtInf aD1 = files.getFirst().pmtInfs().stream()
                .filter(p -> p.key().equals(new PaymentGroupKey(DEBTOR_A, D1, "SEPA", null))).findFirst().orElseThrow();
        assertThat(aD1.lines()).extracting(PaymentLine::instrId).containsExactly("I-1", "I-5");
    }

    @Test
    void neverPutsMoreThanTheLimitIntoOneFile() {
        List<PaymentLine> lines = IntStream.range(0, 2500).mapToObj(i -> line(String.valueOf(i), DEBTOR_A, D1, "SEPA", null)).toList();

        List<PlannedFile> files = planner(1000).plan(lines);

        assertThat(files).extracting(PlannedFile::nbOfTxs).containsExactly(1000, 1000, 500);
        assertThat(files).allSatisfy(f -> assertThat(f.pmtInfs()).hasSize(1));
        assertThat(files.stream().flatMap(f -> f.pmtInfs().stream()).flatMap(p -> p.lines().stream()).map(PaymentLine::instrId))
                .as("every line planned exactly once, in order")
                .containsExactlyElementsOf(lines.stream().map(PaymentLine::instrId).toList());
    }

    @Test
    void aGroupLargerThanTheRemainingSpaceSpillsIntoTheNextFile() {
        List<PaymentLine> lines = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            lines.add(line("a" + i, DEBTOR_A, D1, "SEPA", null));
        }
        for (int i = 0; i < 4; i++) {
            lines.add(line("b" + i, DEBTOR_B, D1, "SEPA", null));
        }

        List<PlannedFile> files = planner(5).plan(lines);

        assertThat(files).hasSize(2);
        assertThat(files.get(0).pmtInfs()).extracting(p -> p.key().debtorIban() + ":" + p.lines().size())
                .containsExactly(DEBTOR_A + ":3", DEBTOR_B + ":2");
        assertThat(files.get(1).pmtInfs()).extracting(p -> p.key().debtorIban() + ":" + p.lines().size())
                .containsExactly(DEBTOR_B + ":2");
    }

    @Test
    void repeatedEndToEndIdsInOneGroupGoToSeparatePmtInfBlocks() {
        List<PaymentLine> lines = List.of(
                line("1", DEBTOR_A, D1, "SEPA", null).withEndToEndId("SAME"),
                line("2", DEBTOR_A, D1, "SEPA", null).withEndToEndId("OTHER"),
                line("3", DEBTOR_A, D1, "SEPA", null).withEndToEndId("SAME"),
                line("4", DEBTOR_A, D1, "SEPA", null).withEndToEndId("SAME"));

        List<PlannedPmtInf> blocks = planner(1000).plan(lines).getFirst().pmtInfs();

        assertThat(blocks).extracting(p -> p.lines().stream().map(PaymentLine::instrId).toList())
                .containsExactly(List.of("I-1", "I-2"), List.of("I-3"), List.of("I-4"));
        assertThat(blocks).allSatisfy(p -> {
            Set<String> e2e = new HashSet<>();
            assertThat(p.lines()).allSatisfy(l -> assertThat(e2e.add(l.endToEndId())).as("unique E2E in PmtInf").isTrue());
        });
    }

    @Test
    void controlTotalsAreComputedPerPmtInfAndPerFile() {
        List<PaymentLine> lines = List.of(
                line("1", DEBTOR_A, D1, "SEPA", null).withAmount("10.10"),
                line("2", DEBTOR_A, D1, "SEPA", null).withAmount("0.90"),
                line("3", DEBTOR_B, D1, "SEPA", null).withAmount("5.00"));

        PlannedFile file = planner(1000).plan(lines).getFirst();

        assertThat(file.pmtInfs()).extracting(p -> p.ctrlSum().toPlainString()).containsExactly("11.00", "5.00");
        assertThat(file.ctrlSum()).isEqualByComparingTo("16.00");
    }

    @Test
    void identifiersAreFreshForEveryFileAndBlock() {
        List<PaymentLine> lines = IntStream.range(0, 7).mapToObj(i -> line(String.valueOf(i), i % 2 == 0 ? DEBTOR_A : DEBTOR_B, D1, "SEPA", null)).toList();

        List<PlannedFile> files = planner(3).plan(lines);

        Set<String> ids = new HashSet<>();
        files.forEach(f -> {
            assertThat(ids.add(f.msgId())).isTrue();
            f.pmtInfs().forEach(p -> assertThat(ids.add(p.pmtInfId())).isTrue());
        });
    }

    @Test
    void nothingToPlan() {
        assertThat(planner(1000).plan(List.of())).isEmpty();
    }

    private static Pain001Planner planner(int max) {
        AtomicInteger seq = new AtomicInteger();
        return new Pain001Planner(max, () -> "ID-" + seq.incrementAndGet());
    }

    static PaymentLine line(String n, String debtorIban, LocalDate date, String svcLvl, String lclInstrm) {
        return new PaymentLine("I-" + n, "E2E-" + n, new BigDecimal("10.00"),
                new PaymentGroupKey(debtorIban, date, svcLvl, lclInstrm),
                "Debtor", "Creditor Ltd", "FR1420041010050500013M02606", "BNPAFRPPXXX", "Invoice " + n, null);
    }
}
