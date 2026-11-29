package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URISyntaxException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Keeps the hand-written fixtures in src/test/resources/fixtures/pain013 honest: each must do what its name says. */
class Pain013FixturesTest {

    private final Pain013Precheck precheck = new Pain013Precheck(Pain013Schema.load());

    @Test
    void validSingleDocument() throws URISyntaxException {
        PrecheckResult r = precheck.run(fixture("valid-single-document.xml"));

        assertThat(r.isFatal()).as(r.fatalError()).isFalse();
        assertThat(r.documents()).singleElement().satisfies(d -> {
            assertThat(d.countedTxs()).isEqualTo(3);
            assertThat(d.controlTotalsMismatch()).isEmpty();
            assertThat(d.txErrors()).isEmpty();
        });
    }

    @Test
    void validMultiDocument() throws URISyntaxException {
        PrecheckResult r = precheck.run(fixture("valid-multi-document.xml"));

        assertThat(r.isFatal()).as(r.fatalError()).isFalse();
        assertThat(r.documents()).extracting(DocumentSummary::msgId).containsExactly("FIX-MULTI-0001", "FIX-MULTI-0002");
        assertThat(r.documents()).allSatisfy(d -> assertThat(d.controlTotalsMismatch()).isEmpty());
    }

    @Test
    void ctrlSumMismatch() throws URISyntaxException {
        PrecheckResult r = precheck.run(fixture("ctrlsum-mismatch.xml"));

        assertThat(r.documents().getFirst().controlTotalsMismatch()).hasValueSatisfying(m ->
                assertThat(m.reasonCode()).isEqualTo("AM10"));
    }

    @Test
    void nbOfTxsMismatch() throws URISyntaxException {
        PrecheckResult r = precheck.run(fixture("nboftxs-mismatch.xml"));

        assertThat(r.documents().getFirst().controlTotalsMismatch()).hasValueSatisfying(m ->
                assertThat(m.reasonCode()).isEqualTo("AM18"));
    }

    private static Path fixture(String name) throws URISyntaxException {
        return Path.of(Pain013FixturesTest.class.getResource("/fixtures/pain013/" + name).toURI());
    }
}
