package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.testsupport.Pain013Xml;
import com.example.rtp.testsupport.Pain013Xml.Tx;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.batch.infrastructure.item.ExecutionContext;

class Pain013ReaderTest {

    @TempDir Path dir;

    @Test
    void streamsEveryTransactionWithItsPaymentInformationHeader() throws Exception {
        Path file = write(Pain013Xml.file(
                Pain013Xml.document("MSG-A")
                        .pmtInf("P1").debtorIban("DE02120300000000202051").tx(Tx.of("E2E-1", "1.00").withCreditorInstrId("C-1"))
                        .done()
                        .pmtInf("P2").reqdExctnDt("2026-12-24").tx("E2E-2", "2.00").done(),
                Pain013Xml.document("MSG-B").pmtInf("P3").tx("E2E-3", "3.00").done()));

        List<RtpCandidate> all = readAll(file, new ExecutionContext());

        assertThat(all).extracting(RtpCandidate::docOrdinal, RtpCandidate::docSeq, c -> c.header().getPmtInfId(),
                        c -> c.tx().getPmtId().getEndToEndId())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(0, 0, "P1", "E2E-1"),
                        org.assertj.core.groups.Tuple.tuple(0, 1, "P2", "E2E-2"),
                        org.assertj.core.groups.Tuple.tuple(1, 0, "P3", "E2E-3"));
        RtpCandidate first = all.getFirst();
        assertThat(first.header().getDbtrAcct().getId().getIBAN()).isEqualTo("DE02120300000000202051");
        assertThat(first.tx().getPmtId().getInstrId()).isEqualTo("C-1");
        assertThat(first.tx().getAmt().getInstdAmt().getCcy()).isEqualTo("EUR");
        assertThat(all.get(1).header().getReqdExctnDt().getDt().toString()).isEqualTo("2026-12-24");
        assertThat(first.header().getCdtTrfTx()).as("header must not hold the transactions").isEmpty();
    }

    @Test
    void readsASingleDocumentFileWithoutEnvelope() throws Exception {
        Path file = write(Pain013Xml.document("MSG-1").withTransactions(4).xml());

        assertThat(readAll(file, new ExecutionContext())).hasSize(4);
    }

    @Test
    void restartSkipsTheTransactionsAlreadyCommitted() throws Exception {
        Path file = write(Pain013Xml.document("MSG-1").withTransactions(5).xml());
        ExecutionContext ctx = new ExecutionContext();
        Pain013Reader first = new Pain013Reader(file);
        first.open(ctx);
        first.read();
        first.read();
        first.update(ctx);
        first.close();

        List<RtpCandidate> rest = readAll(file, ctx);

        assertThat(rest).extracting(RtpCandidate::docSeq).containsExactly(2, 3, 4);
    }

    private List<RtpCandidate> readAll(Path file, ExecutionContext ctx) throws Exception {
        Pain013Reader reader = new Pain013Reader(file);
        reader.open(ctx);
        List<RtpCandidate> out = new ArrayList<>();
        for (RtpCandidate c; (c = reader.read()) != null; ) {
            out.add(c);
        }
        reader.close();
        return out;
    }

    private Path write(String xml) throws IOException {
        Path file = dir.resolve("in-" + System.nanoTime() + ".xml");
        Files.writeString(file, xml);
        return file;
    }
}
