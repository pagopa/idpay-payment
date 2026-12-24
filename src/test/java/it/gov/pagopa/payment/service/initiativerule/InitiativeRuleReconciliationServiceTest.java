package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.config.KafkaConfiguration;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.service.PaymentErrorNotifierService;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InitiativeRuleReconciliationServiceTest {

    private static final String INITIATIVE_ID = "661626073785876cb5aa7601";
    private static final LocalDate START = LocalDate.of(2026, 5, 27);
    private static final LocalDate END = LocalDate.of(2027, 8, 31);
    private static final OffsetDateTime SOURCE_UPDATE = OffsetDateTime.parse("2026-05-27T00:00:00Z");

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

    private InitiativeRuleReconciliationService service;

    @BeforeEach
    void setUp() {
        service = new InitiativeRuleReconciliationService(rewardRuleReader,
                new RewardRuleDocument2InitiativeRuleMapper(), store, errorNotifierService, kafkaConfiguration);
    }

    @Test
    void reportsNoDivergenceWhenBothProjectionsAgree() {
        when(store.findAll()).thenReturn(List.of(policy(new BigDecimal("30"))));
        when(rewardRuleReader.findAll()).thenReturn(List.of(rule("30")));

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(1, summary.policiesChecked());
        assertEquals(1, summary.discountRulesChecked());
        assertEquals(List.of(), summary.divergences());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void toleratesDecimalScaleDifferencesOnThePercentage() {
        when(store.findAll()).thenReturn(List.of(policy(new BigDecimal("30.1250"))));
        // The event projection may store 30.125 while the shared document keeps 30.1250.
        when(rewardRuleReader.findAll()).thenReturn(List.of(rule("30.125")));

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(List.of(), summary.divergences());
    }

    @Test
    void alertsOnFieldDivergence() {
        when(store.findAll()).thenReturn(List.of(policy(new BigDecimal("30"))));
        when(rewardRuleReader.findAll()).thenReturn(List.of(rule("70")));
        stubAlertBinding();

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(1, summary.divergences().size());
        InitiativeRuleReconciliationService.Divergence divergence = summary.divergences().get(0);
        assertEquals("FIELD_DIVERGENCE", divergence.type());
        assertEquals(INITIATIVE_ID, divergence.initiativeId());
        verify(errorNotifierService).notify(any(), any(), anyString(), anyBoolean(), anyBoolean(), any());
    }

    @Test
    void alertsWhenAPolicyDocumentHasNoSharedRule() {
        when(store.findAll()).thenReturn(List.of(policy(new BigDecimal("30"))));
        when(rewardRuleReader.findAll()).thenReturn(List.of());
        stubAlertBinding();

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(1, summary.divergences().size());
        assertEquals("POLICY_WITHOUT_RULE", summary.divergences().get(0).type());
        verify(errorNotifierService).notify(any(), any(), anyString(), anyBoolean(), anyBoolean(), any());
    }

    @Test
    void alertsWhenARepresentableRuleHasNoPolicyDocument() {
        when(store.findAll()).thenReturn(List.of());
        when(rewardRuleReader.findAll()).thenReturn(List.of(rule("30")));
        stubAlertBinding();

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(1, summary.divergences().size());
        assertEquals("RULE_WITHOUT_POLICY", summary.divergences().get(0).type());
        verify(errorNotifierService).notify(any(), any(), anyString(), anyBoolean(), anyBoolean(), any());
    }

    @Test
    void keepsSilenceWhenARepresentableRuleIsIntentionallyNotProjected() {
        // A non-representable DISCOUNT rule (e.g. active thresholds) has no policy by design.
        Document rejected = rule("30");
        rejected.get("initiativeConfig", Document.class).put("dailyThreshold", true);
        when(store.findAll()).thenReturn(List.of());
        when(rewardRuleReader.findAll()).thenReturn(List.of(rejected));

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(List.of(), summary.divergences());
        verifyNoInteractions(errorNotifierService);
    }

    @Test
    void alertsWhenAStalePolicyOutlivesAChangedRule() {
        // The portal switched the initiative to REFUND: the policy should have been removed.
        Document refund = rule("30");
        refund.get("initiativeConfig", Document.class).put("initiativeRewardType", "REFUND");
        when(store.findAll()).thenReturn(List.of(policy(new BigDecimal("30"))));
        when(rewardRuleReader.findAll()).thenReturn(List.of(refund));
        stubAlertBinding();

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(1, summary.divergences().size());
        assertEquals("STALE_POLICY", summary.divergences().get(0).type());
        verify(errorNotifierService).notify(any(), any(), anyString(), anyBoolean(), anyBoolean(), any());
    }

    @Test
    void skipsRefundRulesWithoutAPolicyDocument() {
        Document refund = rule("30");
        refund.get("initiativeConfig", Document.class).put("initiativeRewardType", "REFUND");
        when(store.findAll()).thenReturn(List.of());
        when(rewardRuleReader.findAll()).thenReturn(List.of(refund));

        InitiativeRuleReconciliationService.Summary summary = service.reconcile();

        assertEquals(List.of(), summary.divergences());
        assertEquals(0, summary.discountRulesChecked());
        verifyNoInteractions(errorNotifierService);
    }

    private void stubAlertBinding() {
        when(kafkaConfiguration.getStream()).thenReturn(stream);
        when(stream.getBindings()).thenReturn(Map.of(InitiativeRuleReconciliationService.ERRORS_BINDING, errorsBinding));
    }

    private static InitiativeRuleDocument policy(BigDecimal percentage) {
        return InitiativeRuleDocument.builder()
                .id(INITIATIVE_ID)
                .policyVersion(InitiativeRuleDocument.POLICY_VERSION)
                .rewardPercentage(percentage)
                .beneficiaryType("NF")
                .startDate(START)
                .endDate(END)
                .maxAuthorizations(null)
                .productCaps(null)
                .organizationId(null)
                .sourceUpdateDate(SOURCE_UPDATE)
                .build();
    }

    private static Document rule(String percentage) {
        return new Document("_id", INITIATIVE_ID)
                .append("updateDate", Date.from(START.atStartOfDay(ZoneId.of("UTC")).toInstant()))
                .append("initiativeConfig", new Document("initiativeId", INITIATIVE_ID)
                        .append("initiativeName", "Fixture")
                        .append("initiativeRewardType", "DISCOUNT")
                        .append("beneficiaryType", "NF")
                        .append("startDate", Date.from(START.atStartOfDay(ZoneId.systemDefault()).toInstant()))
                        .append("endDate", Date.from(END.atStartOfDay(ZoneId.systemDefault()).toInstant()))
                        .append("dailyThreshold", false)
                        .append("weeklyThreshold", false)
                        .append("monthlyThreshold", false)
                        .append("yearlyThreshold", false)
                        .append("rewardRule", new Document("_class",
                                        "it.gov.pagopa.reward.dto.rule.reward.RewardValueDTO")
                                .append("rewardValueType", "PERCENTAGE")
                                .append("rewardValue", Decimal128.parse(percentage)))
                        .append("trxRule", new Document()));
    }
}
