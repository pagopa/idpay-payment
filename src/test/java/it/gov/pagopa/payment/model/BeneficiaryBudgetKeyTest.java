package it.gov.pagopa.payment.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.PF;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BeneficiaryBudgetKeyTest {

    @Test
    void resolvesPfByUserIdAndNfByFamilyId() {
        assertEquals(new BeneficiaryBudgetKey("initiative", PF, "user-1"),
                BeneficiaryBudgetKey.resolve("initiative", PF, "user-1", "family"));

        var familyKey = new BeneficiaryBudgetKey("initiative", NF, "family");
        assertEquals(familyKey, BeneficiaryBudgetKey.resolve("initiative", NF, "user-1", "family"));
        assertEquals(familyKey, BeneficiaryBudgetKey.resolve("initiative", NF, "user-2", "family"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void rejectsMissingFamilyWithoutFallingBackToUser(String familyId) {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> BeneficiaryBudgetKey.resolve("initiative", NF, "user-1", familyId));
        assertEquals("familyId is required", exception.getMessage());
    }
}
