package com.example.rtp.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rtp.payment.*}
 *
 * @param auto                build pain.001 right after each round of Decisions
 * @param maxTxsPerFile       Payments per pain.001 file (plan rule 6)
 * @param maxPerCycle         accepted RTPs read per planning cycle
 * @param queue               MQ queue of the Payment App
 * @param initiatingPartyName GrpHdr/InitgPty/Nm
 * @param debtorAgentBic      our BIC, PmtInf/DbtrAgt; required
 * @param defaultServiceLevel used when the pain.013 carried none
 */
@ConfigurationProperties("rtp.payment")
record PaymentProperties(
        @DefaultValue("true") boolean auto,
        @DefaultValue("1000") int maxTxsPerFile,
        @DefaultValue("10000") int maxPerCycle,
        @DefaultValue("RTP.PAIN001.OUT") String queue,
        @DefaultValue("RTP Service") String initiatingPartyName,
        String debtorAgentBic,
        @DefaultValue("SEPA") String defaultServiceLevel) {

    PaymentProperties {
        if (debtorAgentBic == null || debtorAgentBic.isBlank()) {
            throw new IllegalStateException("rtp.payment.debtor-agent-bic (our BIC) must be set");
        }
    }
}
