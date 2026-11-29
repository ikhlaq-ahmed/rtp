package com.example.rtp.lifecycle;

import com.example.rtp.shared.BusinessCalendar;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * When an RTP that has just entered a status must have left it again (docs/plan.md "SLA defaults").
 * {@link StatusChanger} stores the deadline with each change; the timeout sweeper acts on it. Pure.
 */
public class SlaPolicy {

    private final Duration rtpAccepted;
    private final Duration inPain001;
    private final ZoneId businessZone;
    private final BusinessCalendar calendar;

    public SlaPolicy(Duration rtpAccepted, Duration inPain001, ZoneId businessZone, BusinessCalendar calendar) {
        this.rtpAccepted = rtpAccepted;
        this.inPain001 = inPain001;
        this.businessZone = businessZone;
        this.calendar = calendar;
    }

    /**
     * @param executionDate the Payment's execution date; when unknown, today in the business zone
     * @return the deadline, or null for statuses without one (final, TIMED_OUT, RECEIVED)
     */
    public Instant deadline(RtpStatus status, Instant enteredAt, LocalDate executionDate) {
        return switch (status) {
            case RTP_ACCEPTED -> enteredAt.plus(rtpAccepted);
            case IN_PAIN001 -> enteredAt.plus(inPain001);
            case PAYMENT_ACCEPTED_TECH -> {
                LocalDate from = executionDate != null ? executionDate : enteredAt.atZone(businessZone).toLocalDate();
                // the end of the next business day is the start of the calendar day after it
                yield calendar.nextBusinessDayAfter(from).plusDays(1).atStartOfDay(businessZone).toInstant();
            }
            default -> null;
        };
    }
}
