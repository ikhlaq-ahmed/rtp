package com.example.rtp.decision;

import java.time.Clock;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires the rules in their evaluation order. The first rejection wins, so put the rules whose reason
 * matters most to the creditor first: expiry and date before accounts, accounts before limits, duplicates last.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DecisionProperties.class)
class DecisionConfig {

    @Bean
    ExecutionDatePolicy executionDatePolicy(Clock clock, DecisionProperties props) {
        return new ExecutionDatePolicy(clock, props.businessZone(), props.sameDayCutOff());
    }

    @Bean
    @ConditionalOnProperty(name = "rtp.decision.account-directory", havingValue = "stub")
    AccountDirectory stubAccountDirectory(DecisionProperties props) {
        return new StubAccountDirectory(props.stubAccounts());
    }

    @Bean
    List<DecisionRule> decisionRules(Clock clock, ExecutionDatePolicy policy, AccountDirectory accounts,
                                     DecisionProperties props, JdbcClient jdbc) {
        return List.of(
                new ExpiryRule(clock),
                new ExecutionDateRule(policy),
                new DebtorAccountRule(accounts),
                new CreditorAccountRule(),
                new AmountLimitRule(props.maxAmount()),
                new CreditorBlocklistRule(props.blockedCreditors()),
                new DuplicateActiveRtpRule(jdbc));
    }
}
