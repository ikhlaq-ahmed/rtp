package com.example.rtp.ingest;

import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.lifecycle.StatusChanger;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

/**
 * Inserts one chunk of RTPs as RECEIVED, records their creation, then moves the Validation Failures
 * to VALIDATION_FAILED through the state machine. All in the chunk's transaction, so a crash
 * leaves either the whole chunk or none of it.
 */
class RtpWriter implements ItemWriter<NewRtp> {

    private static final String INSERT = """
            INSERT INTO rtp (instr_id, inbound_document_id, doc_seq, orgnl_pmt_inf_id, orgnl_instr_id, end_to_end_id,
                             amount, currency, debtor_iban, debtor_name, creditor_iban, creditor_name,
                             creditor_agent_bic, reqd_exctn_dt, xpry_dt_tm, service_level, local_instrument,
                             rmt_inf_ustrd, rmt_inf_cdtr_ref, current_status,
                             status_reason_code, status_reason_text, created_at, updated_at)
            VALUES (:instrId, :documentId, :docSeq, :orgnlPmtInfId, :orgnlInstrId, :endToEndId,
                    :amount, :currency, :debtorIban, :debtorName, :creditorIban, :creditorName,
                    :creditorAgentBic, :reqdExctnDt, :xpryDtTm, :serviceLevel, :localInstrument,
                    :remittanceText, :creditorReference, 'RECEIVED',
                    :reasonCode, :reasonText, :now, :now)""";

    private final NamedParameterJdbcTemplate jdbc;
    private final StatusChanger statusChanger;
    private final Clock clock;

    RtpWriter(NamedParameterJdbcTemplate jdbc, StatusChanger statusChanger, Clock clock) {
        this.jdbc = jdbc;
        this.statusChanger = statusChanger;
        this.clock = clock;
    }

    @Override
    public void write(Chunk<? extends NewRtp> chunk) {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        SqlParameterSource[] rows = chunk.getItems().stream().map(r -> params(r, now)).toArray(SqlParameterSource[]::new);
        jdbc.batchUpdate(INSERT, rows);

        statusChanger.recordCreated(chunk.getItems().stream()
                .map(r -> new StatusChanger.Created(r.instrId(), r.sourceMsgId()))
                .toList());
        for (NewRtp r : chunk.getItems()) {
            if (r.failure() != null) {
                statusChanger.change(r.instrId(), RtpStatus.VALIDATION_FAILED, r.sourceMsgId());
            }
        }
    }

    private static MapSqlParameterSource params(NewRtp r, LocalDateTime now) {
        return new MapSqlParameterSource()
                .addValue("instrId", r.instrId())
                .addValue("documentId", r.documentId())
                .addValue("docSeq", r.docSeq())
                .addValue("orgnlPmtInfId", r.orgnlPmtInfId())
                .addValue("orgnlInstrId", r.orgnlInstrId())
                .addValue("endToEndId", r.endToEndId())
                .addValue("amount", r.amount())
                .addValue("currency", r.currency())
                .addValue("debtorIban", r.debtorIban())
                .addValue("debtorName", r.debtorName())
                .addValue("creditorIban", r.creditorIban())
                .addValue("creditorName", r.creditorName())
                .addValue("creditorAgentBic", r.creditorAgentBic())
                .addValue("reqdExctnDt", r.reqdExctnDt())
                .addValue("xpryDtTm", r.xpryDtTm())
                .addValue("serviceLevel", r.serviceLevel())
                .addValue("localInstrument", r.localInstrument())
                .addValue("remittanceText", r.remittanceText())
                .addValue("creditorReference", r.creditorReference())
                .addValue("reasonCode", r.failure() == null ? null : r.failure().reasonCode())
                .addValue("reasonText", r.failure() == null ? null : r.failure().text())
                .addValue("now", now);
    }
}
