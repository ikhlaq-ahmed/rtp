package com.example.rtp.outcome;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Keeps the sample messages in src/test/resources/fixtures/pain002 honest: each must do what its comment says. */
class Pain002FixturesTest {

    // The pain.001 the samples answer: PMTINF-A holds Payments 1 and 2, PMTINF-B holds Payment 3.
    static final List<PaymentRef> SENT = List.of(
            new PaymentRef("0193A1B2C3D4E5F60718293A4B5C0001", "PMTINF-A", "INV-2026-0001"),
            new PaymentRef("0193A1B2C3D4E5F60718293A4B5C0002", "PMTINF-A", "INV-2026-0002"),
            new PaymentRef("0193A1B2C3D4E5F60718293A4B5C0003", "PMTINF-B", "INV-2026-0003"));

    final Pain002Reader reader = new Pain002Reader();
    final OutcomeResolver resolver = new OutcomeResolver();

    @Test
    void groupReject() throws IOException {
        assertThat(resolve("group-reject.xml")).containsExactlyInAnyOrder(
                "0001 GROUP RJCT FF01", "0002 GROUP RJCT FF01", "0003 GROUP RJCT FF01");
    }

    @Test
    void partialPmtInfReject() throws IOException {
        assertThat(resolve("partial-pmtinf-reject.xml")).containsExactlyInAnyOrder(
                "0001 TX RJCT AC04", "0003 PMT_INF ACTC null");
    }

    @Test
    void settledByEndToEndId() throws IOException {
        assertThat(resolve("settled-by-endtoendid.xml")).containsExactly("0003 TX ACSC null");
    }

    private List<String> resolve(String name) throws IOException {
        Pain002Report report = reader.read(Files.readString(Path.of("src/test/resources/fixtures/pain002", name)));
        return resolver.resolve(report, SENT).stream()
                .map(o -> o.payment().instrId().substring(28) + " " + o.level() + " " + o.status().code() + " "
                        + o.status().reasonCode())
                .toList();
    }
}
