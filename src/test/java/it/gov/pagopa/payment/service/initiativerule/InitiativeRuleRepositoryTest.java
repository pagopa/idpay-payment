package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.mongo.MongoTest;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import com.mongodb.client.result.UpdateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@MongoTest
@Import(InitiativeRuleRepository.class)
class InitiativeRuleRepositoryTest {

    private static final String INITIATIVE_ID = "661626073785876cb5aa7601";
    private static final OffsetDateTime FIRST = OffsetDateTime.parse("2026-05-01T09:00:00Z");
    private static final OffsetDateTime SECOND = OffsetDateTime.parse("2026-06-01T09:00:00Z");

    @Autowired
    private InitiativeRuleRepository store;
    @Autowired
    private MongoOperations mongo;

    @AfterEach
    void removeFixture() {
        mongo.getCollection(mongo.getCollectionName(InitiativeRuleDocument.class))
                .drop();
    }

    @Test
    void insertsWhenAbsentAndReadsBackById() {
        InitiativeRuleDocument document = policy(FIRST).extendedVoucherEnabled(false).build();

        assertEquals(InitiativeRuleRepository.WriteOutcome.APPLIED, store.upsertOrderSafe(document));

        InitiativeRuleDocument stored = store.findById(INITIATIVE_ID).orElseThrow();
        assertEquals(INITIATIVE_ID, stored.getId());
        assertEquals("FIXTURE_INITIATIVE", stored.getInitiativeName());
        assertEquals(new BigDecimal("30.1250"), stored.getRewardPercentage());
        assertEquals("NF", stored.getBeneficiaryType());
        assertEquals(LocalDate.of(2026, 5, 1), stored.getStartDate());
        assertEquals(LocalDate.of(2026, 12, 31), stored.getEndDate());
        assertEquals(4L, stored.getMaxAuthorizations());
        assertEquals(Map.of("type-a", 3000L, "type-b", 7000L), stored.getProductCaps());
        assertEquals(20000L, stored.getBeneficiaryBudgetCents());
        assertEquals(30, stored.getVoucherDurationDays());
        assertEquals(true, stored.getDynamicVoucherEnabled());
        assertEquals(false, stored.getExtendedVoucherEnabled());
        assertEquals(12, stored.getAuthorizationExpirationMinutes());
        assertEquals("DEC26", stored.getPdfVoucherTemplate());
        assertEquals("https://example.test/logo.png", stored.getPdfLogoURL());
        assertEquals("organization", stored.getOrganizationId());
        assertEquals(FIRST.toInstant(), stored.getSourceUpdateDate().toInstant());
        assertEquals(1, store.findAll().size());
    }

    @Test
    void appliesAnIncomingDocumentWhenTheStoredOneIsOlder() {
        store.upsertOrderSafe(policy(FIRST).rewardPercentage(new BigDecimal("30")).build());

        InitiativeRuleRepository.WriteOutcome outcome =
                store.upsertOrderSafe(policy(SECOND).rewardPercentage(new BigDecimal("70")).build());

        assertEquals(InitiativeRuleRepository.WriteOutcome.APPLIED, outcome);
        InitiativeRuleDocument stored = store.findById(INITIATIVE_ID).orElseThrow();
        assertEquals(new BigDecimal("70"), stored.getRewardPercentage());
        assertEquals(SECOND.toInstant(), stored.getSourceUpdateDate().toInstant());
        assertEquals(1, store.findAll().size());
    }

    @Test
    void ignoresAnIdenticalReplayWithoutCorruptingTheDocument() {
        InitiativeRuleDocument document = policy(FIRST).build();
        store.upsertOrderSafe(document);

        InitiativeRuleRepository.WriteOutcome outcome = store.upsertOrderSafe(policy(FIRST).build());

        assertEquals(InitiativeRuleRepository.WriteOutcome.IGNORED, outcome);
        assertEquals(1, store.findAll().size());
        assertEquals(FIRST.toInstant(), store.findById(INITIATIVE_ID).orElseThrow().getSourceUpdateDate().toInstant());
    }

    @Test
    void ignoresAnOutOfOrderOlderEventWhenTheStoredDocumentIsNewer() {
        store.upsertOrderSafe(policy(SECOND).rewardPercentage(new BigDecimal("70")).build());

        InitiativeRuleRepository.WriteOutcome outcome =
                store.upsertOrderSafe(policy(FIRST).rewardPercentage(new BigDecimal("30")).build());

        assertEquals(InitiativeRuleRepository.WriteOutcome.IGNORED, outcome);
        InitiativeRuleDocument stored = store.findById(INITIATIVE_ID).orElseThrow();
        assertEquals(new BigDecimal("70"), stored.getRewardPercentage());
        assertEquals(SECOND.toInstant(), stored.getSourceUpdateDate().toInstant());
    }

    @Test
    void replacesNullableFieldsOnUpdate() {
        store.upsertOrderSafe(policy(FIRST).productCaps(Map.of("type-a", 1000L)).maxAuthorizations(2L)
                .extendedVoucherEnabled(false).build());

        store.upsertOrderSafe(policy(SECOND).productCaps(null).maxAuthorizations(null)
                .initiativeName(null).build());

        InitiativeRuleDocument stored = store.findById(INITIATIVE_ID).orElseThrow();
        assertNull(stored.getProductCaps());
        assertNull(stored.getMaxAuthorizations());
        assertNull(stored.getExtendedVoucherEnabled());
        assertNull(stored.getInitiativeName());
    }

    @Test
    void deletesByIdempotently() {
        store.upsertOrderSafe(policy(FIRST).build());

        assertTrue(store.deleteById(INITIATIVE_ID));
        assertFalse(store.deleteById(INITIATIVE_ID));
        assertTrue(store.findById(INITIATIVE_ID).isEmpty());
    }

    @Test
    void rejectsDocumentsWithoutIdOrSourceUpdateDate() {
        InitiativeRuleDocument blankId = policy(FIRST).id(" ").build();
        InitiativeRuleDocument nullId = policy(FIRST).id(null).build();
        InitiativeRuleDocument withoutSourceUpdateDate = policy(FIRST).sourceUpdateDate(null).build();

        assertThrows(IllegalArgumentException.class, () -> store.upsertOrderSafe(blankId));
        assertThrows(IllegalArgumentException.class, () -> store.upsertOrderSafe(nullId));
        assertThrows(IllegalArgumentException.class, () -> store.upsertOrderSafe(withoutSourceUpdateDate));
    }

    @Test
    void reappliesTheIncomingDocumentWhenAnOlderWriterWonTheInsertRace() {
        // Consumer and backfill can both miss the conditional update on an absent document: if the
        // older writer inserts first, the newer one loses the insert - but the stored document is
        // now older than the incoming one, so the guarded update must be re-run, not given up on.
        MongoOperations raceMongo = mock(MongoOperations.class);
        InitiativeRuleRepository racedStore = new InitiativeRuleRepository(raceMongo);
        InitiativeRuleDocument incoming = policy(SECOND).build();
        when(raceMongo.updateFirst(any(Query.class), any(Update.class), eq(InitiativeRuleDocument.class)))
                .thenReturn(UpdateResult.acknowledged(0, null, null), UpdateResult.acknowledged(1, 1L, null));
        when(raceMongo.insert(any(InitiativeRuleDocument.class))).thenThrow(new DuplicateKeyException("duplicate key"));

        assertEquals(InitiativeRuleRepository.WriteOutcome.APPLIED, racedStore.upsertOrderSafe(incoming));

        verify(raceMongo, times(2)).updateFirst(any(Query.class), any(Update.class), eq(InitiativeRuleDocument.class));
    }

    @Test
    void ignoresTheIncomingDocumentWhenTheStoredOneIsStillNewerAfterTheInsertRace() {
        MongoOperations raceMongo = mock(MongoOperations.class);
        InitiativeRuleRepository racedStore = new InitiativeRuleRepository(raceMongo);
        InitiativeRuleDocument incoming = policy(FIRST).build();
        when(raceMongo.updateFirst(any(Query.class), any(Update.class), eq(InitiativeRuleDocument.class)))
                .thenReturn(UpdateResult.acknowledged(0, null, null), UpdateResult.acknowledged(0, null, null));
        when(raceMongo.insert(any(InitiativeRuleDocument.class))).thenThrow(new DuplicateKeyException("duplicate key"));

        assertEquals(InitiativeRuleRepository.WriteOutcome.IGNORED, racedStore.upsertOrderSafe(incoming));

        verify(raceMongo, times(2)).updateFirst(any(Query.class), any(Update.class), eq(InitiativeRuleDocument.class));
    }

    private static InitiativeRuleDocument.InitiativeRuleDocumentBuilder policy(OffsetDateTime sourceUpdateDate) {
        return InitiativeRuleDocument.builder()
                .id(INITIATIVE_ID)
                .initiativeName("FIXTURE_INITIATIVE")
                .policyVersion(InitiativeRuleDocument.POLICY_VERSION)
                .rewardPercentage(new BigDecimal("30.1250"))
                .beneficiaryType("NF")
                .startDate(LocalDate.of(2026, 5, 1))
                .endDate(LocalDate.of(2026, 12, 31))
                .maxAuthorizations(4L)
                .beneficiaryBudgetCents(20000L)
                .productCaps(Map.of("type-a", 3000L, "type-b", 7000L))
                .voucherDurationDays(30)
                .dynamicVoucherEnabled(true)
                .authorizationExpirationMinutes(12)
                .pdfVoucherTemplate("DEC26")
                .pdfLogoURL("https://example.test/logo.png")
                .organizationId("organization")
                .sourceUpdateDate(sourceUpdateDate);
    }
}
