package com.example.rtp.reporting;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.convention.TestBean;

/** The same flow with rtp.reporting.report-payment-outcomes=false: the creditor only ever hears our Decision. */
@SpringBootTest(properties = "rtp.reporting.report-payment-outcomes=false")
class DeltaReporterWithoutOutcomesTest extends DeltaReporterTest {

    @TestBean
    Clock clock;

    static Clock clock() {
        return DeltaReporterTest.clock();
    }

    @Test
    void paymentOutcomesAreNotReportedAndClearTheirFlag() throws Exception {
        String msgId = ingestTwoAcceptedOneRejected();
        reporter.report();

        settleFirstRejectSecond(msgId);
        reporter.report();

        assertThat(reportsFor(msgId)).hasSize(1);
        assertThat(rtps(msgId)).containsExactlyInAnyOrder(
                "SETTLED reported=RTP_ACCEPTED due=false",
                "PAYMENT_REJECTED reported=RTP_ACCEPTED due=false",
                "RTP_REJECTED reported=RTP_REJECTED due=false");
    }

    @Override
    @Test
    void paymentOutcomesComeInANewReportWithNewIdsAndOnlyTheChangedRtps() {
        // Not applicable with the flag off; covered by paymentOutcomesAreNotReportedAndClearTheirFlag.
    }
}
