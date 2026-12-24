package it.gov.pagopa.payment.event.consumer;

import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleProjectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

import java.util.function.Consumer;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class InitiativeRuleUpdateConsumerTest {

    @Mock
    private InitiativeRuleProjectionService initiativeRuleProjectionService;

    @InjectMocks
    private InitiativeRuleUpdateConsumer initiativeRuleRuleConsumer;

    private Consumer<Message<String>> ruleUpdateConsumer;

    @BeforeEach
    void setUp() {
        ruleUpdateConsumer = initiativeRuleRuleConsumer.ruleUpdateConsumer();
    }

    @Test
    void delegatesTheRawMessageToTheProjectionService() {
        Message<String> message = MessageBuilder.withPayload("{}").build();

        ruleUpdateConsumer.accept(message);

        verify(initiativeRuleProjectionService).consume(message);
    }
}
