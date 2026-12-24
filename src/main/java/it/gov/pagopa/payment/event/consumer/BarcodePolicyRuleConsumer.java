package it.gov.pagopa.payment.event.consumer;

import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyProjectionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;

import java.util.function.Consumer;

/**
 * Consumes the portal {@code idpay-rule-update} events with a Payment-owned consumer group and
 * projects the barcode policy documents. The raw payload is parsed by the projection service so
 * malformed events are alerted and skipped instead of blocking the partition.
 */
@Slf4j
@Configuration
public class BarcodePolicyRuleConsumer {

    private final BarcodePolicyProjectionService barcodePolicyProjectionService;

    public BarcodePolicyRuleConsumer(BarcodePolicyProjectionService barcodePolicyProjectionService) {
        this.barcodePolicyProjectionService = barcodePolicyProjectionService;
    }

    @Bean
    public Consumer<Message<String>> ruleUpdateConsumer() {
        return barcodePolicyProjectionService::consume;
    }
}
