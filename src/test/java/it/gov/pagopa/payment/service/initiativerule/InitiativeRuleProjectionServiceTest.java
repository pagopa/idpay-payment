package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.config.KafkaConfiguration;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.service.PaymentErrorNotifierService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InitiativeRuleProjectionServiceTest {

    private static final String INITIATIVE_ID = "661626073785876cb5aa7601";
    private static final OffsetDateTime UPDATE_DATE = OffsetDateTime.parse("2026-12-24T10:00:00+01:00");

    @Mock
    private InitiativeRuleRepository store;
    @Mock
    private PaymentErrorNotifierService errorNotifierService;
    @Mock
    private KafkaConfiguration kafkaConfiguration;
    @Mock
    private KafkaConfiguration.Stream stream;
    @Mock
    private KafkaConfiguration.KafkaInfoDTO sourceBinding;

    private InitiativeRuleProjectionService service;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new it.gov.pagopa.common.config.JsonConfig().objectMapper();
        RuleUpdate2InitiativeRuleMapper mapper = new RuleUpdate2InitiativeRuleMapper();
        service = new InitiativeRuleProjectionService(store, mapper, errorNotifierService, kafkaConfiguration,
                objectMapper);
    }

    private Message<String> raw(String payload) {
        return MessageBuilder.withPayload(payload).build();
    }

    @Test
    void projectsARepresentableDiscountEvent() {
        when(store.upsertOrderSafe(any())).thenReturn(InitiativeRuleRepository.WriteOutcome.APPLIED);

        InitiativeRuleProjectionService.ProjectionOutcome outcome =
                service.consume(raw(validDiscountEvent()));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.PROJECTED, outcome);
        var document = ArgumentCaptor.forClass(InitiativeRuleDocument.class);
        verify(store).upsertOrderSafe(document.capture());
        assertEquals(INITIATIVE_ID, document.getValue().getId());
        assertEquals(new BigDecimal("30"), document.getValue().getRewardPercentage());
        assertEquals("NF", document.getValue().getBeneficiaryType());
        assertEquals(UPDATE_DATE, document.getValue().getSourceUpdateDate());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void ignoresUnmodeledPortalFieldsAndProjectsVoucherSettingsMissingFromThePortalSpec() {
        when(store.upsertOrderSafe(any())).thenReturn(InitiativeRuleRepository.WriteOutcome.APPLIED);
        // The portal asyncapi spec does not document organizationVat/createdBy/additionalInfo/… nor
        // the voucher fields below; the live payload does (voucher_dinamico fixture). The projection
        // must ignore the unmodeled fields and still project the modeled voucher settings.
        String payload = validDiscountEvent()
                .replace("\"organizationId\": \"organization\",", """
                        "organizationId": "organization",
                        "organizationVat": "IT01234567892",
                        "createdBy": "user-id",
                        "updatedBy": "user-id",
                        "creationDate": "2026-01-01T00:00:00Z",
                        "emailFlux": "notify@example.com",
                        "atecoCodes": ["01.11.00"],
                        "additionalInfo": {"serviceId": "JLCBZFP5X6997R5QRZM08Z1O1W"},
                        "beneficiaryRule": {"apiKeyClientId": "api-key"},
                        "refundRule": {"timeParameter": {"timeType": "DAILY"}},""")
                .replace("\"voucherDurationDays\": 30", """
                        "voucherDurationDays": 30,
                        "budgetCents": 5000000,
                        "beneficiaryKnown": false,
                        "rankingEnabled": false,
                        "rankingStartDate": "2026-04-01",
                        "rankingEndDate": "2026-04-30",
                        "descriptionMap": {"it": "Test initiative"},
                        "initiativeSeries": "SERIES_2024",
                        "checkPastOnboardingsSeries": false,
                        "dynamicVoucherEnabled": true,
                        "extendedVoucherEnabled": false,
                        "authorizationExpirationMinutes": 12""");

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.PROJECTED, outcome);
        var document = ArgumentCaptor.forClass(InitiativeRuleDocument.class);
        verify(store).upsertOrderSafe(document.capture());
        assertEquals(new BigDecimal("30"), document.getValue().getRewardPercentage());
        assertEquals("NF", document.getValue().getBeneficiaryType());
        assertEquals(Boolean.TRUE, document.getValue().getDynamicVoucherEnabled());
        assertEquals(Boolean.FALSE, document.getValue().getExtendedVoucherEnabled());
        assertEquals(12, document.getValue().getAuthorizationExpirationMinutes());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void replayOfTheSameEventIsIdempotentAtTheStore() {
        when(store.upsertOrderSafe(any())).thenReturn(InitiativeRuleRepository.WriteOutcome.APPLIED,
                InitiativeRuleRepository.WriteOutcome.IGNORED);
        String payload = validDiscountEvent();

        service.consume(raw(payload));
        service.consume(raw(payload));

        var documents = ArgumentCaptor.forClass(InitiativeRuleDocument.class);
        verify(store, times(2)).upsertOrderSafe(documents.capture());
        assertEquals(documents.getAllValues().get(0), documents.getAllValues().get(1));
    }

    @Test
    void skipsRefundInitiativesAndRemovesAnyStalePolicyWithoutAlerting() {
        String payload = validDiscountEvent().replace("\"DISCOUNT\"", "\"REFUND\"");
        when(store.deleteById(INITIATIVE_ID)).thenReturn(true);

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.REFUND_INITIATIVE, outcome);
        verify(store).deleteById(INITIATIVE_ID);
        verify(store, never()).upsertOrderSafe(any());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void deactivatesThePolicyWhenTheInitiativeIsDisabled() {
        String payload = validDiscountEvent().replace("\"enabled\": true", "\"enabled\": false");
        when(store.deleteById(INITIATIVE_ID)).thenReturn(true);

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.DEACTIVATED, outcome);
        verify(store).deleteById(INITIATIVE_ID);
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void rejectsNonRepresentableContentWithAnAlertAndRemovesTheStalePolicy() {
        stubSourceBinding();
        when(store.deleteById(INITIATIVE_ID)).thenReturn(true);
        String payload = validDiscountEvent().replace("\"PERCENTAGE\"", "\"ABSOLUTE\"");

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.REJECTED, outcome);
        verify(store).deleteById(INITIATIVE_ID);
        verify(store, never()).upsertOrderSafe(any());
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void rejectsAnUnknownRewardTypeLikeUnrepresentableContent() {
        stubSourceBinding();
        String payload = validDiscountEvent().replace("\"DISCOUNT\"", "\"CASHBACK\"");

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.REJECTED, outcome);
        verify(store).deleteById(INITIATIVE_ID);
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void alertsAndSkipsUnparseablePayloadsWithoutTouchingTheStore() {
        stubSourceBinding();

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw("{not-json"));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.MALFORMED, outcome);
        verifyNoInteractions(store);
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void alertsAndKeepsTheLastGoodProjectionForEnvelopeWithoutIdentity() {
        stubSourceBinding();
        String payload = validDiscountEvent().replace("\"" + INITIATIVE_ID + "\"", "\"\"");

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.MALFORMED, outcome);
        verifyNoInteractions(store);
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void alertsAndKeepsTheLastGoodProjectionForNullPayload() {
        stubSourceBinding();
        // A JSON null parses into a null event: same MALFORMED contract as an unparseable payload.
        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw("null"));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.MALFORMED, outcome);
        verifyNoInteractions(store);
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void alertsForEventWithoutUpdateDate() {
        stubSourceBinding();
        // Renaming the key makes the field absent from the event (the renamed key is ignored as unknown).
        String payload = validDiscountEvent().replace("\"updateDate\":", "\"updateDateX\":");

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.MALFORMED, service.consume(raw(payload)));
        verifyNoInteractions(store);
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void alertsForEventWithoutGeneral() {
        stubSourceBinding();
        String payload = validDiscountEvent().replace("\"general\":", "\"generalX\":");

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.MALFORMED, service.consume(raw(payload)));
        verifyNoInteractions(store);
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void alertsForEventWithoutRewardRule() {
        stubSourceBinding();
        String payload = validDiscountEvent().replace("\"rewardRule\":", "\"rewardRuleX\":");

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.MALFORMED, service.consume(raw(payload)));
        verifyNoInteractions(store);
        verify(errorNotifierService).notify(eq(sourceBinding), any(), anyString(), eq(false), eq(true), any());
    }

    @Test
    void skipsRefundWithoutStalePolicyQuietly() {
        String payload = validDiscountEvent().replace("\"DISCOUNT\"", "\"REFUND\"");
        when(store.deleteById(INITIATIVE_ID)).thenReturn(false);

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.REFUND_INITIATIVE, outcome);
        verify(store).deleteById(INITIATIVE_ID);
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void projectsEventsWithThePortalLocalTimestampFormat() {
        when(store.upsertOrderSafe(any())).thenReturn(InitiativeRuleRepository.WriteOutcome.APPLIED);
        // The portal publishes the initiative entity directly: updateDate is a LocalDateTime
        // (no offset), e.g. "2026-12-24T10:00:00.123456" - the format the live payload carries.
        String payload = validDiscountEvent()
                .replace("\"updateDate\": \"2026-12-24T10:00:00+01:00\"",
                        "\"updateDate\": \"2026-12-24T10:00:00.123456\"");

        InitiativeRuleProjectionService.ProjectionOutcome outcome = service.consume(raw(payload));

        assertEquals(InitiativeRuleProjectionService.ProjectionOutcome.PROJECTED, outcome);
        var document = ArgumentCaptor.forClass(InitiativeRuleDocument.class);
        verify(store).upsertOrderSafe(document.capture());
        assertEquals(OffsetDateTime.parse("2026-12-24T10:00:00.123456+01:00"),
                document.getValue().getSourceUpdateDate());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void deletesThePolicyOnTheInitiativeDeletionCommand() {
        when(store.deleteById(INITIATIVE_ID)).thenReturn(true);

        service.handleInitiativeDeleted(INITIATIVE_ID);

        verify(store).deleteById(INITIATIVE_ID);
    }

    private void stubSourceBinding() {
        when(kafkaConfiguration.getStream()).thenReturn(stream);
        when(stream.getBindings()).thenReturn(Map.of(InitiativeRuleProjectionService.RULE_UPDATE_BINDING, sourceBinding));
    }

    private static String validDiscountEvent() {
        return """
                {
                  "initiativeId": "%s",
                  "initiativeName": "Bonus Elettrodomestici",
                  "organizationId": "organization",
                  "updateDate": "2026-12-24T10:00:00+01:00",
                  "status": "PUBLISHED",
                  "enabled": true,
                  "initiativeRewardType": "DISCOUNT",
                  "general": {
                    "beneficiaryType": "NF",
                    "beneficiaryBudgetCents": 20000,
                    "startDate": "2026-05-01",
                    "endDate": "2026-12-31",
                    "voucherDurationDays": 30
                  },
                  "rewardRule": {
                    "_type": "rewardValue",
                    "rewardValueType": "PERCENTAGE",
                    "rewardValue": 30
                  },
                  "trxRule": {}
                }
                """.formatted(INITIATIVE_ID);
    }
}
