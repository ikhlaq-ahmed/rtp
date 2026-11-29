package com.example.rtp.outcome;

import com.example.rtp.outcome.ResolvedOutcome.Level;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Turns a pain.002 into one {@link ResolvedOutcome} per Payment it speaks about (plan rule 7). Pure.
 *
 * <ul>
 *   <li>The nearest level that carries a status wins: TxSts, then PmtInfSts, then GrpSts.</li>
 *   <li>PART never passes down: Payments under a PART level that are not listed get nothing.</li>
 *   <li>A transaction entry is matched by OrgnlInstrId (our InstrId). Without it, by OrgnlPmtInfId plus
 *       OrgnlEndToEndId, which is unique within a PmtInf (ADR-0003). An entry whose references don't all
 *       agree with what we sent is unmatched, never guessed.</li>
 * </ul>
 */
public final class OutcomeResolver {

    public List<ResolvedOutcome> resolve(Pain002Report report, List<PaymentRef> sent) {
        Map<String, PaymentRef> byInstrId = new HashMap<>();
        Map<String, List<PaymentRef>> byPmtInf = new LinkedHashMap<>();
        Map<PmtInfAndE2e, PaymentRef> byPmtInfAndE2e = new HashMap<>();
        for (PaymentRef p : sent) {
            byInstrId.put(p.instrId(), p);
            byPmtInf.computeIfAbsent(p.pmtInfId(), k -> new ArrayList<>()).add(p);
            byPmtInfAndE2e.put(new PmtInfAndE2e(p.pmtInfId(), p.endToEndId()), p);
        }

        List<ResolvedOutcome> out = new ArrayList<>();
        Set<String> listedPmtInfs = new HashSet<>();
        Inherited fromGroup = inheritFrom(report.group(), Level.GROUP);

        for (PmtInfReport block : report.pmtInfs()) {
            List<PaymentRef> inBlock = byPmtInf.get(block.orgnlPmtInfId());
            if (inBlock == null) {
                if (block.txs().isEmpty()) {
                    out.add(unmatched(Level.PMT_INF, block.orgnlPmtInfId(), null, block.status()));
                }
                for (TxReport t : block.txs()) {
                    out.add(unmatched(Level.TX, block.orgnlPmtInfId(), t, t.status()));
                }
                continue;
            }
            listedPmtInfs.add(block.orgnlPmtInfId());
            Inherited forBlock = block.status().present() ? inheritFrom(block.status(), Level.PMT_INF) : fromGroup;

            Set<String> listed = new HashSet<>();
            for (TxReport t : block.txs()) {
                PaymentRef ref = match(t, block.orgnlPmtInfId(), byInstrId, byPmtInfAndE2e);
                if (ref == null) {
                    out.add(unmatched(Level.TX, block.orgnlPmtInfId(), t, t.status()));
                    continue;
                }
                listed.add(ref.instrId());
                if (t.status().present()) {
                    out.add(fromEntry(ref, block, t, Level.TX, t.status()));
                } else if (forBlock != null) {
                    out.add(fromEntry(ref, block, t, forBlock.level(), forBlock.status()));
                } else {
                    out.add(fromEntry(ref, block, t, Level.TX, StatusInfo.NONE));
                }
            }
            if (forBlock != null) {
                for (PaymentRef p : inBlock) {
                    if (!listed.contains(p.instrId())) {
                        out.add(inherited(p, forBlock));
                    }
                }
            }
        }

        if (fromGroup != null) {
            byPmtInf.forEach((pmtInfId, payments) -> {
                if (!listedPmtInfs.contains(pmtInfId)) {
                    payments.forEach(p -> out.add(inherited(p, fromGroup)));
                }
            });
        }
        return out;
    }

    private record PmtInfAndE2e(String pmtInfId, String endToEndId) {
    }

    /** A status that passes down to the level below; null stands for none (absent, or PART). */
    private record Inherited(Level level, StatusInfo status) {
    }

    private static Inherited inheritFrom(StatusInfo status, Level level) {
        return status.present() && !status.partial() ? new Inherited(level, status) : null;
    }

    private static PaymentRef match(TxReport t, String pmtInfId, Map<String, PaymentRef> byInstrId,
                                    Map<PmtInfAndE2e, PaymentRef> byPmtInfAndE2e) {
        PaymentRef ref;
        if (t.orgnlInstrId() != null) {
            ref = byInstrId.get(t.orgnlInstrId());
        } else if (t.orgnlEndToEndId() != null) {
            ref = byPmtInfAndE2e.get(new PmtInfAndE2e(pmtInfId, t.orgnlEndToEndId()));
        } else {
            ref = null;
        }
        if (ref == null || !ref.pmtInfId().equals(pmtInfId)) {
            return null;
        }
        if (t.orgnlEndToEndId() != null && !Objects.equals(ref.endToEndId(), t.orgnlEndToEndId())) {
            return null;
        }
        return ref;
    }

    private static ResolvedOutcome fromEntry(PaymentRef ref, PmtInfReport block, TxReport t, Level level,
                                             StatusInfo status) {
        return new ResolvedOutcome(ref, level, block.orgnlPmtInfId(), t.orgnlInstrId(), t.orgnlEndToEndId(),
                t.stsId(), status);
    }

    private static ResolvedOutcome inherited(PaymentRef p, Inherited from) {
        return new ResolvedOutcome(p, from.level(), p.pmtInfId(), null, null, null, from.status());
    }

    private static ResolvedOutcome unmatched(Level level, String pmtInfId, TxReport t, StatusInfo status) {
        return new ResolvedOutcome(null, level, pmtInfId, t == null ? null : t.orgnlInstrId(),
                t == null ? null : t.orgnlEndToEndId(), t == null ? null : t.stsId(), status);
    }
}
