package it.gov.pagopa.payment.event.consumer;

import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleProjectionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;

import java.util.function.Consumer;

/**
 * Consumes the portal {@code idpay-rule-update} events with a Payment-owned consumer group and
 * projects the initiative rule documents. The raw payload is parsed by the projection service so
 * malformed events are alerted and skipped instead of blocking the partition.
 */
@Slf4j
@Configuration
public class InitiativeRuleUpdateConsumer {

    private final InitiativeRuleProjectionService initiativeRuleProjectionService;

    public InitiativeRuleUpdateConsumer(InitiativeRuleProjectionService initiativeRuleProjectionService) {
        this.initiativeRuleProjectionService = initiativeRuleProjectionService;
    }

    @Bean
    public Consumer<Message<String>> ruleUpdateConsumer() {
        return initiativeRuleProjectionService::consume;
    }
}
