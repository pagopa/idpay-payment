package it.gov.pagopa.payment.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey.BeneficiaryType.INDIVIDUAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BeneficiarySpendBudgetKeyTest {

    @Test
    void resolvesIndividualByUserIdAndNfByFamilyId() {
        assertEquals(new BeneficiarySpendBudgetKey("initiative", INDIVIDUAL, "user-1"),
                BeneficiarySpendBudgetKey.resolve("initiative", INDIVIDUAL, "user-1", "family"));

        var familyKey = new BeneficiarySpendBudgetKey("initiative", NF, "family");
        assertEquals(familyKey, BeneficiarySpendBudgetKey.resolve("initiative", NF, "user-1", "family"));
        assertEquals(familyKey, BeneficiarySpendBudgetKey.resolve("initiative", NF, "user-2", "family"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void rejectsMissingFamilyWithoutFallingBackToUser(String familyId) {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> BeneficiarySpendBudgetKey.resolve("initiative", NF, "user-1", familyId));
        assertEquals("familyId is required", exception.getMessage());
    }
}
