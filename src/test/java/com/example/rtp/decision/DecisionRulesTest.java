package com.example.rtp.decision;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** One nested class per starter rule. Each rule either passes or names its ISO reason code. */
class DecisionRulesTest {

    static final ZoneId BRUSSELS = ZoneId.of("Europe/Brussels");
    static final Instant NOW = Instant.parse("2026-11-30T09:00:00Z"); // 10:00 in Brussels
    static final Clock CLOCK = Clock.fixed(NOW, BRUSSELS);
    static final LocalDate TODAY = LocalDate.of(2026, 11, 30);

    static DecisionInput rtp() {
        return new DecisionInput("INSTR-1", "DOC-1", "DE89370400440532013000", "FR1420041010050500013M02606",
                "BNPAFRPPXXX", "E2E-1", new BigDecimal("100.00"), TODAY.plusDays(1),
                LocalDateTime.of(2026, 12, 5, 0, 0));
    }

    @Nested
    class Expiry {
        final ExpiryRule rule = new ExpiryRule(CLOCK);

        @Test
        void expiryInTheFuturePasses() {
            assertThat(rule.evaluate(rtp())).isEmpty();
        }

        @Test
        void noExpiryPasses() {
            assertThat(rule.evaluate(rtp().withXpryDtTm(null))).isEmpty();
        }

        @Test
        void expiryInThePastIsAexr() {
            LocalDateTime past = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).minusMinutes(1);

            assertThat(rule.evaluate(rtp().withXpryDtTm(past))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("AEXR"));
        }
    }

    @Nested
    class ExecutionDate {
        final ExecutionDateRule rule = new ExecutionDateRule(new ExecutionDatePolicy(CLOCK, BRUSSELS, LocalTime.of(15, 0)));

        @Test
        void futureDatePasses() {
            assertThat(rule.evaluate(rtp())).isEmpty();
        }

        @Test
        void pastDateBeforeCutOffPasses() {
            assertThat(rule.evaluate(rtp().withReqdExctnDt(TODAY.minusDays(1)))).isEmpty();
        }

        @Test
        void missingDateIsDt01() {
            assertThat(rule.evaluate(rtp().withReqdExctnDt(null))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("DT01"));
        }
    }

    @Nested
    class DebtorAccount {
        final AccountDirectory directory = iban -> Optional.ofNullable(Map.of(
                "DE89370400440532013000", AccountStatus.OPEN,
                "DE11111111111111111111", AccountStatus.CLOSED,
                "DE22222222222222222222", AccountStatus.BLOCKED).get(iban));
        final DebtorAccountRule rule = new DebtorAccountRule(directory);

        @Test
        void openAccountOnOurBookPasses() {
            assertThat(rule.evaluate(rtp())).isEmpty();
        }

        @Test
        void missingAccountIsAc01() {
            assertThat(rule.evaluate(rtp().withDebtorIban(null))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("AC01"));
        }

        @Test
        void accountNotOnOurBookIsAc01() {
            assertThat(rule.evaluate(rtp().withDebtorIban("NL91ABNA0417164300"))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("AC01"));
        }

        @Test
        void closedAccountIsAc04() {
            assertThat(rule.evaluate(rtp().withDebtorIban("DE11111111111111111111"))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("AC04"));
        }

        @Test
        void blockedAccountIsAc06() {
            assertThat(rule.evaluate(rtp().withDebtorIban("DE22222222222222222222"))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("AC06"));
        }
    }

    @Nested
    class CreditorAccount {
        final CreditorAccountRule rule = new CreditorAccountRule();

        @Test
        void presentAccountPasses() {
            assertThat(rule.evaluate(rtp())).isEmpty();
        }

        @Test
        void missingAccountIsAc03() {
            assertThat(rule.evaluate(rtp().withCreditorIban(null))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("AC03"));
        }
    }

    @Nested
    class AmountLimit {
        final AmountLimitRule rule = new AmountLimitRule(new BigDecimal("1000.00"));

        @Test
        void amountAtTheLimitPasses() {
            assertThat(rule.evaluate(rtp().withAmount(new BigDecimal("1000.00")))).isEmpty();
        }

        @Test
        void amountAboveTheLimitIsAm02() {
            assertThat(rule.evaluate(rtp().withAmount(new BigDecimal("1000.01")))).hasValueSatisfying(r -> {
                assertThat(r.reasonCode()).isEqualTo("AM02");
                assertThat(r.text()).contains("1000.00");
            });
        }
    }

    @Nested
    class CreditorBlocklist {
        final CreditorBlocklistRule rule = new CreditorBlocklistRule(Set.of("FR7630006000011234567890189", "BADBFRPPXXX"));

        @Test
        void unlistedCreditorPasses() {
            assertThat(rule.evaluate(rtp())).isEmpty();
        }

        @Test
        void blockedIbanIsMs03() {
            assertThat(rule.evaluate(rtp().withCreditorIban("FR7630006000011234567890189"))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("MS03"));
        }

        @Test
        void blockedCreditorAgentBicIsMs03() {
            assertThat(rule.evaluate(rtp().withCreditorAgentBic("BADBFRPPXXX"))).hasValueSatisfying(r ->
                    assertThat(r.reasonCode()).isEqualTo("MS03"));
        }
    }
}
