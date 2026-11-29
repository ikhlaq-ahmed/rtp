package com.example.rtp.reconciliation;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_ACCEPTED_TECH;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_REJECTED;
import static com.example.rtp.lifecycle.RtpStatus.RECEIVED;
import static com.example.rtp.lifecycle.RtpStatus.RTP_ACCEPTED;
import static com.example.rtp.lifecycle.RtpStatus.RTP_REJECTED;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static com.example.rtp.lifecycle.RtpStatus.TIMED_OUT;
import static com.example.rtp.lifecycle.RtpStatus.VALIDATION_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.reconciliation.Reconciliation.Check;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * received = validation_failed + rtp_rejected + settled + payment_rejected + pending, for counts and amounts
 * (docs/plan.md "Reconciliation"). Pending is every non-final status, TIMED_OUT included (ADR-0002).
 */
class ReconciliationCalculatorTest {

    @Test
    void everyRtpInABucketBalancesCountsAndAmounts() {
        Reconciliation r = ReconciliationCalculator.reconcile(facts(7, "700.00", Map.of(
                VALIDATION_FAILED, tally(1, "100.00"),
                RTP_REJECTED, tally(1, "100.00"),
                SETTLED, tally(2, "200.00"),
                PAYMENT_REJECTED, tally(1, "100.00"),
                PAYMENT_ACCEPTED_TECH, tally(1, "100.00"),
                TIMED_OUT, tally(1, "100.00"))));

        assertThat(r.countCheck()).isEqualTo(Check.BALANCED);
        assertThat(r.amountCheck()).isEqualTo(Check.BALANCED);
        assertThat(r.countDifference()).isZero();
        assertThat(r.amountDifference()).isEqualByComparingTo("0");
        assertThat(r.buckets().get(Bucket.PENDING)).isEqualTo(tally(2, "200.00"));
        assertThat(r.settledAmount()).isEqualByComparingTo("200.00");
        assertThat(r.complete()).as("two still pending").isFalse();
    }

    @Test
    void pendingIncludesEveryNonFinalStatus() {
        Reconciliation r = ReconciliationCalculator.reconcile(facts(5, "50.00", Map.of(
                RECEIVED, tally(1, "10.00"), RTP_ACCEPTED, tally(1, "10.00"), IN_PAIN001, tally(1, "10.00"),
                PAYMENT_ACCEPTED_TECH, tally(1, "10.00"), TIMED_OUT, tally(1, "10.00"))));

        assertThat(r.buckets()).containsEntry(Bucket.PENDING, tally(5, "50.00"));
        assertThat(r.buckets().get(Bucket.SETTLED)).isEqualTo(Tally.ZERO);
    }

    @Test
    void allFinalAndBalancedIsComplete() {
        Reconciliation r = ReconciliationCalculator.reconcile(facts(3, "30.00", Map.of(
                SETTLED, tally(2, "20.00"), RTP_REJECTED, tally(1, "10.00"))));

        assertThat(r.complete()).isTrue();
    }

    @Test
    void missingRtpsUnbalanceTheCount() {
        Reconciliation r = ReconciliationCalculator.reconcile(facts(4, "40.00", Map.of(SETTLED, tally(3, "30.00"))));

        assertThat(r.countCheck()).isEqualTo(Check.UNBALANCED);
        assertThat(r.countDifference()).isEqualTo(1);
        assertThat(r.amountCheck()).isEqualTo(Check.UNBALANCED);
        assertThat(r.amountDifference()).isEqualByComparingTo("10.00");
        assertThat(r.complete()).isFalse();
    }

    @Test
    void amountsCompareByValueNotScale() {
        Reconciliation r = ReconciliationCalculator.reconcile(facts(1, "10.00000", Map.of(SETTLED, tally(1, "10.00"))));

        assertThat(r.amountCheck()).isEqualTo(Check.BALANCED);
    }

    @Test
    void withoutCtrlSumTheAmountIsNotChecked() {
        Reconciliation r = ReconciliationCalculator.reconcile(facts(1, null, Map.of(SETTLED, tally(1, "10.00"))));

        assertThat(r.amountCheck()).isEqualTo(Check.NOT_CHECKED);
        assertThat(r.amountDifference()).isNull();
        assertThat(r.complete()).as("an unchecked amount doesn't block completion").isTrue();
    }

    @Test
    void anRtpWithoutAmountMakesTheAmountUncheckable() {
        Reconciliation r = ReconciliationCalculator.reconcile(facts(2, "20.00", Map.of(
                SETTLED, tally(1, "10.00"), VALIDATION_FAILED, new Tally(1, BigDecimal.ZERO, 1))));

        assertThat(r.countCheck()).isEqualTo(Check.BALANCED);
        assertThat(r.amountCheck()).isEqualTo(Check.NOT_CHECKED);
    }

    @Test
    void rejectedFileHasNoEquation() {
        Reconciliation r = ReconciliationCalculator.reconcile(
                new FileFacts(9L, "REJECTED_CONTROL_TOTALS", 3, new BigDecimal("30.00"), Map.of()));

        assertThat(r.countCheck()).isEqualTo(Check.NOT_APPLICABLE);
        assertThat(r.amountCheck()).isEqualTo(Check.NOT_APPLICABLE);
        assertThat(r.buckets()).isEmpty();
        assertThat(r.complete()).isTrue();
    }

    private static FileFacts facts(int declaredCount, String declaredAmount, Map<RtpStatus, Tally> byStatus) {
        return new FileFacts(1L, "ACCEPTED", declaredCount, declaredAmount == null ? null : new BigDecimal(declaredAmount),
                byStatus);
    }

    private static Tally tally(int count, String amount) {
        return new Tally(count, new BigDecimal(amount), 0);
    }
}
