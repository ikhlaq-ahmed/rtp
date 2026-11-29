package com.example.rtp.reporting;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rtp.reporting.*}
 *
 * @param reportPaymentOutcomes also report ACSC / RJCT from the Payment App, not only our Decision
 * @param destination           outbox destination: {@code fileact:<channel>} or an MQ queue name
 * @param maxItemsPerReport     a Document with more changes than this gets several pain.014 in one run
 * @param documentsPerRun       Documents handled per reporter run
 * @param initiatingPartyName   GrpHdr/InitgPty/Nm
 * @param initiatingPartyBic    GrpHdr/InitgPty/Id/OrgId/AnyBIC: our BIC; required
 */
@ConfigurationProperties("rtp.reporting")
record ReportingProperties(
        @DefaultValue("true") boolean reportPaymentOutcomes,
        @DefaultValue("fileact:pain014") String destination,
        @DefaultValue("10000") int maxItemsPerReport,
        @DefaultValue("500") int documentsPerRun,
        @DefaultValue("RTP Service") String initiatingPartyName,
        String initiatingPartyBic) {

    ReportingProperties {
        if (initiatingPartyBic == null || initiatingPartyBic.isBlank()) {
            throw new IllegalStateException("rtp.reporting.initiating-party-bic (our BIC) must be set");
        }
    }
}
