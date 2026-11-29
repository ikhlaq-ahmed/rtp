package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.iso.pain013.ActiveOrHistoricCurrencyAndAmount;
import com.example.rtp.iso.pain013.AmountType4Choice;
import com.example.rtp.iso.pain013.CreditTransferTransaction35;
import com.example.rtp.iso.pain013.EquivalentAmount2;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RtpFieldRulesTest {

    @Test
    void eurAmountWithTwoDecimalsPasses() {
        assertThat(RtpFieldRules.check(tx("EUR", "12.34"))).isEmpty();
    }

    @Test
    void trailingZerosBeyondTwoDecimalsAreStillCents() {
        assertThat(RtpFieldRules.check(tx("EUR", "12.34000"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"USD", "GBP", "CHF"})
    void nonEurCurrencyIsNotAllowed(String ccy) {
        assertThat(RtpFieldRules.check(tx(ccy, "10.00"))).hasValueSatisfying(f -> {
            assertThat(f.reasonCode()).isEqualTo("AM03");
            assertThat(f.text()).contains(ccy);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "1.005"})
    void zeroOrSubCentAmountIsInvalid(String amount) {
        assertThat(RtpFieldRules.check(tx("EUR", amount))).hasValueSatisfying(f ->
                assertThat(f.reasonCode()).isEqualTo("AM12"));
    }

    @Test
    void equivalentAmountIsNotAllowedBecauseSrtpIsEurInstructedAmountOnly() {
        CreditTransferTransaction35 tx = new CreditTransferTransaction35();
        AmountType4Choice amt = new AmountType4Choice();
        amt.setEqvtAmt(new EquivalentAmount2());
        tx.setAmt(amt);

        assertThat(RtpFieldRules.check(tx)).hasValueSatisfying(f -> assertThat(f.reasonCode()).isEqualTo("AM03"));
    }

    @Test
    void missingAmountIsInvalid() {
        assertThat(RtpFieldRules.check(new CreditTransferTransaction35())).hasValueSatisfying(f ->
                assertThat(f.reasonCode()).isEqualTo("AM12"));
    }

    private static CreditTransferTransaction35 tx(String ccy, String amount) {
        ActiveOrHistoricCurrencyAndAmount instd = new ActiveOrHistoricCurrencyAndAmount();
        instd.setCcy(ccy);
        instd.setValue(new BigDecimal(amount));
        AmountType4Choice amt = new AmountType4Choice();
        amt.setInstdAmt(instd);
        CreditTransferTransaction35 tx = new CreditTransferTransaction35();
        tx.setAmt(amt);
        return tx;
    }
}
