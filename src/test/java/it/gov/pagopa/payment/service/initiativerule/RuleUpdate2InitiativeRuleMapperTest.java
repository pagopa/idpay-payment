package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.payment.dto.event.RuleUpdateEventDTO;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleUpdate2InitiativeRuleMapperTest {

    private static final String INITIATIVE_ID = "661626073785876cb5aa7601";
    private static final OffsetDateTime UPDATE_DATE = OffsetDateTime.parse("2026-12-24T10:00:00+01:00");
    private static final LocalDate START = LocalDate.of(2026, 5, 1);
    private static final LocalDate END = LocalDate.of(2026, 12, 31);

    private final RuleUpdate2InitiativeRuleMapper mapper = new RuleUpdate2InitiativeRuleMapper();

    @Test
    void mapsEverySupportedFieldOfADiscountEvent() {
        RuleUpdateEventDTO event = validEvent();
        event.setInitiativeName("Bonus Decoder");
        event.setOrganizationId("organization");
        event.getGeneral().setBeneficiaryBudgetCents(7000L);
        event.getGeneral().setProductTypeBudgetCents(Map.of("DTSC", 3000L, "TV", 7000L));
        event.getGeneral().setVoucherDurationDays(30);
        event.getGeneral().setDynamicVoucherEnabled(true);
        event.getGeneral().setExtendedVoucherEnabled(false);
        event.getGeneral().setAuthorizationExpirationMinutes(12);
        event.getGeneral().setPdfVoucherTemplate("DEC26");
        event.getGeneral().setPdfLogoURL("https://example.test/logo.png");
        event.getTrxRule().setTrxCount(count(1L, true, 2L, false));

        InitiativeRuleDocument document = mapper.map(event);

        assertEquals(INITIATIVE_ID, document.getId());
        assertEquals("Bonus Decoder", document.getInitiativeName());
        assertEquals(InitiativeRuleDocument.POLICY_VERSION, document.getPolicyVersion());
        assertEquals(new BigDecimal("70"), document.getRewardPercentage());
        assertEquals("NF", document.getBeneficiaryType());
        assertEquals(START, document.getStartDate());
        assertEquals(END, document.getEndDate());
        assertEquals(1L, document.getMaxAuthorizations());
        assertEquals(7000L, document.getBeneficiaryBudgetCents());
        assertEquals(Map.of("DTSC", 3000L, "TV", 7000L), document.getProductCaps());
        assertEquals(30, document.getVoucherDurationDays());
        assertEquals(true, document.getDynamicVoucherEnabled());
        assertEquals(false, document.getExtendedVoucherEnabled());
        assertEquals(12, document.getAuthorizationExpirationMinutes());
        assertEquals("DEC26", document.getPdfVoucherTemplate());
        assertEquals("https://example.test/logo.png", document.getPdfLogoURL());
        assertEquals("organization", document.getOrganizationId());
        assertEquals(UPDATE_DATE, document.getSourceUpdateDate());
    }

    @Test
    void mapsAnEventWithoutTrxRuleOrOptionalSettings() {
        RuleUpdateEventDTO event = validEvent();
        event.getGeneral().setProductTypeBudgetCents(null);
        event.setTrxRule(null);

        InitiativeRuleDocument document = mapper.map(event);

        assertNull(document.getMaxAuthorizations());
        assertNull(document.getProductCaps());
        assertNull(document.getBeneficiaryBudgetCents());
        assertNull(document.getVoucherDurationDays());
        assertNull(document.getDynamicVoucherEnabled());
        assertNull(document.getExtendedVoucherEnabled());
        assertNull(document.getAuthorizationExpirationMinutes());
    }

    @Test
    void mapsAnEmptyTrxRuleAsUnlimited() {
        RuleUpdateEventDTO event = validEvent();
        event.getTrxRule().setRewardLimits(List.of());

        assertNull(mapper.map(event).getMaxAuthorizations());
    }

    @ParameterizedTest
    @MethodSource("trxCountBoundaries")
    void normalizesTrxCountBoundaries(Long to, Boolean toIncluded, Long expected) {
        RuleUpdateEventDTO event = validEvent();
        event.getTrxRule().setTrxCount(count(1L, true, to, toIncluded));

        assertEquals(expected, mapper.map(event).getMaxAuthorizations());
    }

    private static Stream<org.junit.jupiter.params.provider.Arguments> trxCountBoundaries() {
        return Stream.of(
                Arguments.of(1L, true, 1L),
                Arguments.of(2L, false, 1L),
                Arguments.of(0L, true, 0L),
                Arguments.of(1L, false, 0L),
                Arguments.of(100L, true, 100L));
    }

    @ParameterizedTest
    @MethodSource("rejectedEvents")
    void rejectsNonRepresentableEvents(Consumer<RuleUpdateEventDTO> change, String expectedReason) {
        RuleUpdateEventDTO event = validEvent();
        change.accept(event);

        InitiativeRuleNotRepresentedException exception =
                assertThrows(InitiativeRuleNotRepresentedException.class, () -> mapper.map(event));
        assertTrue(exception.getMessage().contains(expectedReason),
                "expected reason containing '%s' but got '%s'".formatted(expectedReason, exception.getMessage()));
    }

    private static Stream<org.junit.jupiter.params.provider.Arguments> rejectedEvents() {
        return Stream.of(
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.setInitiativeRewardType("REFUND"),
                        "DISCOUNT"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.setInitiativeRewardType("CASHBACK"),
                        "DISCOUNT"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.setGeneral(null),
                        "general is required"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getGeneral().setBeneficiaryType("PG"),
                        "beneficiaryType must be PF or NF"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getGeneral().setBeneficiaryType(null),
                        "beneficiaryType must be PF or NF"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getGeneral().setStartDate(null),
                        "startDate and endDate"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getGeneral().setEndDate(null),
                        "startDate and endDate"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getGeneral().setStartDate(END.plusDays(1)),
                        "must not be after endDate"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getRewardRule().setRewardValueType("ABSOLUTE"),
                        "flat PERCENTAGE"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getRewardRule().setRewardValueType(null),
                        "flat PERCENTAGE"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getRewardRule().setRewardValue(null),
                        "rewardValue"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getRewardRule().setRewardValue(new BigDecimal("-0.01")),
                        "between 0 and 100"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getRewardRule().setRewardValue(new BigDecimal("100.01")),
                        "between 0 and 100"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.setRewardRule(null),
                        "rewardRule is required"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getGeneral()
                                .setProductTypeBudgetCents(Map.of("DTSC", -1L)),
                        "nonnegative cents"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getGeneral()
                                .setProductTypeBudgetCents(Map.of(" ", 100L)),
                        "nonnegative cents"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule()
                                .setDaysOfWeek(List.of(Map.of("daysOfWeek", List.of("MONDAY")))),
                        "daysOfWeek"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule()
                                .setThreshold(Map.of("fromCents", 100)),
                        "threshold"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule()
                                .setMccFilter(Map.of("values", List.of("5411"))),
                        "mccFilter"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule()
                                .setRewardLimits(List.of(limit("DAILY", 1000L))),
                        "rewardLimits"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule().setTrxCount(count(1L, true, 0L, false)),
                        "nonnegative maximum"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule().setTrxCount(count(1L, true, null, true)),
                        "upper bound"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule().setTrxCount(count(1L, true, 2L, null)),
                        "toIncluded"),
                Arguments.of(
                        (Consumer<RuleUpdateEventDTO>) event -> event.getTrxRule().setTrxCount(count(1L, null, 2L, false)),
                        "fromIncluded"));
    }

    private static RuleUpdateEventDTO validEvent() {
        RuleUpdateEventDTO event = new RuleUpdateEventDTO();
        event.setInitiativeId(INITIATIVE_ID);
        event.setUpdateDate(UPDATE_DATE);
        event.setInitiativeRewardType("DISCOUNT");
        event.setStatus("PUBLISHED");
        event.setEnabled(true);
        RuleUpdateEventDTO.General general = new RuleUpdateEventDTO.General();
        general.setBeneficiaryType("NF");
        general.setStartDate(START);
        general.setEndDate(END);
        event.setGeneral(general);
        RuleUpdateEventDTO.RewardRulePayload rewardRule = new RuleUpdateEventDTO.RewardRulePayload();
        rewardRule.setType("rewardValue");
        rewardRule.setRewardValueType("PERCENTAGE");
        rewardRule.setRewardValue(new BigDecimal("70"));
        event.setRewardRule(rewardRule);
        event.setTrxRule(new RuleUpdateEventDTO.TrxRulePayload());
        return event;
    }

    private static RuleUpdateEventDTO.TrxCount count(Long from, Boolean fromIncluded, Long to, Boolean toIncluded) {
        return RuleUpdateEventDTO.TrxCount.builder()
                .from(from).fromIncluded(fromIncluded).to(to).toIncluded(toIncluded).build();
    }

    private static RuleUpdateEventDTO.RewardLimitPayload limit(String frequency, Long cents) {
        return RuleUpdateEventDTO.RewardLimitPayload.builder().frequency(frequency).rewardLimitCents(cents).build();
    }
}
