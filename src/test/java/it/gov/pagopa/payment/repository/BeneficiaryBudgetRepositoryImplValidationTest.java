package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.simple.JdbcClient;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class BeneficiaryBudgetRepositoryImplValidationTest {

    private static final BeneficiaryBudgetKey KEY = new BeneficiaryBudgetKey("initiative", NF, "family");

    @ParameterizedTest
    @CsvSource({"-1, 200", "50, -1"})
    void releaseAllocationRejectsNegativeDeltas(long spendCents, long transactionAmountCents) {
        JdbcClient jdbcClient = mock(JdbcClient.class);
        var repository = new BeneficiaryBudgetRepositoryImpl(jdbcClient);
        var budget = new BeneficiaryBudget(KEY, 100, 50, 1, 1, 200);

        var error = assertThrows(IllegalArgumentException.class,
                () -> repository.releaseAllocation(budget, spendCents, transactionAmountCents));

        assertEquals("Invalid allocation reversal delta", error.getMessage());
        verifyNoInteractions(jdbcClient);
    }

    @ParameterizedTest
    @CsvSource({"-1, 0", "50, -1"})
    void applyCaptureRejectsNegativeDeltas(long capturedCents, long releasedCents) {
        JdbcClient jdbcClient = mock(JdbcClient.class);
        var repository = new BeneficiaryBudgetRepositoryImpl(jdbcClient);
        var budget = new BeneficiaryBudget(KEY, 100, 50, 1, 1, 200);

        assertThrows(IllegalArgumentException.class, () -> repository.applyCapture(budget, capturedCents, releasedCents));

        verifyNoInteractions(jdbcClient);
    }
}
