package com.example.rtp.decision;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * AM05 (duplication): another RTP with the same creditor account, EndToEndId and amount is still active,
 * i.e. accepted and not yet final. EndToEndId alone is not unique, so all three must match.
 * RTPs are decided in file order, so the first one wins and later copies are rejected.
 *
 * <p>For a page of Decisions, the active RTPs that could match are loaded in one query ({@link #prepare}), and
 * RTPs accepted earlier in the same page are added as they are accepted. Outside a page (a single evaluate),
 * it asks the database directly.
 */
class DuplicateActiveRtpRule implements DecisionRule {

    private static final String ACTIVE = "('RTP_ACCEPTED', 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH', 'TIMED_OUT')";
    /** IBANs and EndToEndIds per query: 2 x 500 parameters, under SQL Server's 2,100. */
    private static final int CHUNK = 500;

    private final JdbcClient jdbc;
    /** Active RTPs that share a key with the current page; null outside a page. */
    private Map<Key, String> active;

    DuplicateActiveRtpRule(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Amounts compare by value: 10.5 and 10.50000 are the same amount. */
    private record Key(String iban, String e2e, BigDecimal amount) {
        static Key of(String iban, String e2e, BigDecimal amount) {
            return new Key(iban, e2e, amount.stripTrailingZeros());
        }
    }

    @Override
    public void prepare(List<DecisionInput> page) {
        Map<Key, String> found = new HashMap<>();
        List<DecisionInput> keyed = page.stream()
                .filter(r -> r.creditorIban() != null && r.endToEndId() != null && r.amount() != null).toList();
        Set<Key> wanted = new java.util.HashSet<>();
        keyed.forEach(r -> wanted.add(Key.of(r.creditorIban(), r.endToEndId(), r.amount())));
        for (int i = 0; i < keyed.size(); i += CHUNK) {
            List<DecisionInput> part = keyed.subList(i, Math.min(keyed.size(), i + CHUNK));
            Set<String> ibans = new LinkedHashSet<>();
            Set<String> e2es = new LinkedHashSet<>();
            part.forEach(r -> { ibans.add(r.creditorIban()); e2es.add(r.endToEndId()); });
            jdbc.sql("""
                            SELECT instr_id, creditor_iban, end_to_end_id, amount FROM rtp
                            WHERE creditor_iban IN (:ibans) AND end_to_end_id IN (:e2es)
                              AND current_status IN %s""".formatted(ACTIVE))
                    .param("ibans", new ArrayList<>(ibans)).param("e2es", new ArrayList<>(e2es))
                    .query((rs, n) -> {
                        Key k = Key.of(rs.getString(2), rs.getString(3), rs.getBigDecimal(4));
                        if (wanted.contains(k)) {
                            found.merge(k, rs.getString(1), (a, b) -> a.compareTo(b) <= 0 ? a : b);   // lowest id, as before
                        }
                        return null;
                    }).list();
        }
        active = found;
    }

    @Override
    public void accepted(DecisionInput rtp) {
        if (active != null && rtp.creditorIban() != null && rtp.endToEndId() != null && rtp.amount() != null) {
            active.putIfAbsent(Key.of(rtp.creditorIban(), rtp.endToEndId(), rtp.amount()), rtp.instrId());
        }
    }

    @Override
    public void pageDone() {
        active = null;
    }

    @Override
    public Optional<Rejection> evaluate(DecisionInput rtp) {
        if (rtp.creditorIban() == null || rtp.endToEndId() == null || rtp.amount() == null) {
            return Optional.empty();
        }
        Optional<String> other = active != null
                ? Optional.ofNullable(active.get(Key.of(rtp.creditorIban(), rtp.endToEndId(), rtp.amount())))
                        .filter(id -> !id.equals(rtp.instrId()))
                : jdbc.sql("""
                                SELECT instr_id FROM rtp
                                WHERE creditor_iban = :iban AND end_to_end_id = :e2e AND amount = :amount
                                  AND instr_id <> :self
                                  AND current_status IN %s
                                ORDER BY instr_id
                                OFFSET 0 ROWS FETCH NEXT 1 ROWS ONLY""".formatted(ACTIVE))
                        .param("iban", rtp.creditorIban())
                        .param("e2e", rtp.endToEndId())
                        .param("amount", rtp.amount())
                        .param("self", rtp.instrId())
                        .query(String.class)
                        .optional();
        return other.map(id -> new Rejection("AM05", "Duplicate of active RTP " + id));
    }
}
