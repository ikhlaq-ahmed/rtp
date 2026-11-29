package com.example.rtp.reporting;

import com.example.rtp.lifecycle.RtpStatus;
import java.util.Optional;

/**
 * What a Status Report tells the creditor about an RTP in a given status. Pure; the single definition.
 *
 * <p>The creditor sees our Decision (ACCP or RJCT) and, when Payment Outcomes are reported, the outcome
 * (ACSC or RJCT). Our internal steps (IN_PAIN001, PAYMENT_ACCEPTED_TECH, TIMED_OUT) still mean "accepted":
 * an RTP that went from RTP_ACCEPTED to IN_PAIN001 between two reporter runs is reported as accepted, never
 * skipped. {@code rtp.last_reported_status} holds the value returned here.
 */
public final class ReportedStatus {

    private ReportedStatus() {
    }

    /** The status to report for {@code current}; empty while there is nothing to tell (RECEIVED). */
    public static Optional<RtpStatus> of(RtpStatus current, boolean reportPaymentOutcomes) {
        return Optional.ofNullable(switch (current) {
            case RECEIVED -> null;
            case VALIDATION_FAILED, RTP_REJECTED -> current;
            case RTP_ACCEPTED, IN_PAIN001, PAYMENT_ACCEPTED_TECH, TIMED_OUT -> RtpStatus.RTP_ACCEPTED;
            case SETTLED, PAYMENT_REJECTED -> reportPaymentOutcomes ? current : RtpStatus.RTP_ACCEPTED;
        });
    }

    /** TxSts for a reported status. */
    public static String isoCode(RtpStatus reported) {
        return switch (reported) {
            case RTP_ACCEPTED -> "ACCP";
            case VALIDATION_FAILED, RTP_REJECTED, PAYMENT_REJECTED -> "RJCT";
            case SETTLED -> "ACSC";
            default -> throw new IllegalArgumentException(reported + " is never reported");
        };
    }
}
