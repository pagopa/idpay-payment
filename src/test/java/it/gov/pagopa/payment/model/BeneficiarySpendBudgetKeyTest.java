package it.gov.pagopa.payment.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey.BeneficiaryType.HOUSEHOLD;
import static it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey.BeneficiaryType.INDIVIDUAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BeneficiarySpendBudgetKeyTest {

    @Test
    void resolvesIndividualByUserAndHouseholdByFamily() {
        assertEquals(new BeneficiarySpendBudgetKey("initiative", INDIVIDUAL, "user-1"),
                BeneficiarySpendBudgetKey.resolve("initiative", INDIVIDUAL, "user-1", "family"));

        var household = new BeneficiarySpendBudgetKey("initiative", HOUSEHOLD, "family");
        assertEquals(household, BeneficiarySpendBudgetKey.resolve("initiative", HOUSEHOLD, "user-1", "family"));
        assertEquals(household, BeneficiarySpendBudgetKey.resolve("initiative", HOUSEHOLD, "user-2", "family"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void rejectsMissingFamilyWithoutFallingBackToUser(String familyId) {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> BeneficiarySpendBudgetKey.resolve("initiative", HOUSEHOLD, "user-1", familyId));
        assertEquals("familyId is required", exception.getMessage());
    }
}
