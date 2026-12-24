package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.config.KafkaConfiguration;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.service.PaymentErrorNotifierService;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InitiativeRuleBackfillServiceTest {

    private static final LocalDate START = LocalDate.of(2026, 5, 27);
    private static final Date UPDATE = Date.from(START.atStartOfDay(ZoneId.of("UTC")).toInstant());

    @Mock
    private RewardRuleDocumentReader rewardRuleReader;
    @Mock
    private InitiativeRuleStore store;
    @Mock
    private PaymentErrorNotifierService errorNotifierService;
    @Mock
    private KafkaConfiguration kafkaConfiguration;
    @Mock
    private KafkaConfiguration.Stream stream;
    @Mock
    private KafkaConfiguration.KafkaInfoDTO errorsBinding;

    private InitiativeRuleBackfillService service;

    @BeforeEach
    void setUp() {
        service = new InitiativeRuleBackfillService(rewardRuleReader, new RewardRuleDocument2InitiativeRuleMapper(),
                store, errorNotifierService, kafkaConfiguration);
    }

    @Test
    void projectsEveryLiveDiscountInitiativeAndSkipsRefund() {
        Document discount = rule("decoder-id");
        Document refund = rule("refund-id");
        refund.get("initiativeConfig", Document.class).put("initiativeRewardType", "REFUND");
        when(rewardRuleReader.findAll()).thenReturn(List.of(discount, refund));
        when(store.upsertOrderSafe(any())).thenReturn(InitiativeRuleStore.WriteOutcome.APPLIED);

        InitiativeRuleBackfillService.Summary summary = service.backfill();

        assertEquals(2, summary.scanned());
        assertEquals(1, summary.projected());
        assertEquals(0, summary.ignoredStale());
        assertEquals(1, summary.skippedNotBarcode());
        assertEquals(0, summary.rejected());
        var document = ArgumentCaptor.forClass(InitiativeRuleDocument.class);
        verify(store).upsertOrderSafe(document.capture());
        assertEquals("decoder-id", document.getValue().getId());
        assertEquals(new BigDecimal("30"), document.getValue().getRewardPercentage());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void countsStaleDocumentsAsIgnoredWithoutAlerting() {
        when(rewardRuleReader.findAll()).thenReturn(List.of(rule("decoder-id")));
        when(store.upsertOrderSafe(any())).thenReturn(InitiativeRuleStore.WriteOutcome.IGNORED);

        InitiativeRuleBackfillService.Summary summary = service.backfill();

        assertEquals(1, summary.ignoredStale());
        assertEquals(0, summary.projected());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void alertsOnNonRepresentableInitiativesAndKeepsGoing() {
        Document rejected = rule("threshold-initiative");
        rejected.get("initiativeConfig", Document.class).put("dailyThreshold", true);
        when(rewardRuleReader.findAll()).thenReturn(List.of(rule("decoder-id"), rejected));
        when(store.upsertOrderSafe(any())).thenReturn(InitiativeRuleStore.WriteOutcome.APPLIED);
        when(kafkaConfiguration.getStream()).thenReturn(stream);
        when(stream.getBindings()).thenReturn(Map.of(InitiativeRuleBackfillService.ERRORS_BINDING, errorsBinding));

        InitiativeRuleBackfillService.Summary summary = service.backfill();

        assertEquals(1, summary.projected());
        assertEquals(1, summary.rejected());
        assertEquals(2, summary.details().size());
        verify(errorNotifierService).notify(eq(errorsBinding), any(), anyString(), eq(false), eq(true), any());
    }

    private static Document rule(String initiativeId) {
        return new Document("_id", initiativeId)
                .append("updateDate", UPDATE)
                .append("initiativeConfig", new Document("initiativeId", initiativeId)
                        .append("initiativeName", "Fixture")
                        .append("initiativeRewardType", "DISCOUNT")
                        .append("beneficiaryType", "NF")
                        .append("startDate", Date.from(START.atStartOfDay(ZoneId.systemDefault()).toInstant()))
                        .append("endDate", Date.from(START.plusYears(1).atStartOfDay(ZoneId.systemDefault()).toInstant()))
                        .append("dailyThreshold", false)
                        .append("weeklyThreshold", false)
                        .append("monthlyThreshold", false)
                        .append("yearlyThreshold", false)
                        .append("rewardRule", new Document("_class",
                                        "it.gov.pagopa.reward.dto.rule.reward.RewardValueDTO")
                                .append("rewardValueType", "PERCENTAGE")
                                .append("rewardValue", Decimal128.parse("30")))
                        .append("trxRule", new Document()));
    }
}
