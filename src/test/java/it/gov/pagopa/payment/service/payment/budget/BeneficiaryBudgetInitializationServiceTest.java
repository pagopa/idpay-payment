package it.gov.pagopa.payment.service.payment.budget;

import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetAmountConflictException;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetInitializationInvalidException;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.SnapshotId;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE;
import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BeneficiaryBudgetInitializationServiceTest {

    private static final Instant PUBLISHED = Instant.parse("2026-11-30T09:00:00Z");

    @Mock
    private BarcodeRewardPolicyRepository policies;
    @Mock
    private BeneficiaryBudgetRepository budgets;
    @InjectMocks
    private BeneficiaryBudgetInitializationServiceImpl service;

    @Test
    void reportsUnavailablePolicyWithDomainException() {
        var cause = new IllegalStateException("Missing policy");
        when(policies.getPublishedPolicy("initiative")).thenThrow(cause);

        var exception = assertThrows(BeneficiaryBudgetPolicyUnavailableException.class,
                () -> service.initialize("initiative", "user", null, 42));

        assertEquals(PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE, exception.getCode());
        assertSame(cause, exception.getCause());
        verifyNoInteractions(budgets);
    }

    @Test
    void reportsInvalidBeneficiaryKeyWithDomainException() {
        publishedPolicy(BeneficiaryType.NF);

        var exception = assertThrows(BeneficiaryBudgetInitializationInvalidException.class,
                () -> service.initialize("initiative", "user", null, 42));

        assertEquals(PAYMENT_INVALID_REQUEST, exception.getCode());
        assertEquals("familyId is required", exception.getMessage());
        verifyNoInteractions(budgets);
    }

    @Test
    void letsBudgetConflictDomainExceptionPropagate() {
        publishedPolicy(BeneficiaryType.PF);
        var key = new BeneficiaryBudgetKey("initiative", BeneficiaryType.PF, "user");
        var conflict = new BeneficiaryBudgetAmountConflictException();
        doThrow(conflict).when(budgets).initialize(key, 42);

        var exception = assertThrows(BeneficiaryBudgetAmountConflictException.class,
                () -> service.initialize("initiative", "user", null, 42));

        assertSame(conflict, exception);
        verify(budgets).initialize(key, 42);
    }

    private void publishedPolicy(BeneficiaryType type) {
        when(policies.getPublishedPolicy("initiative")).thenReturn(
                new BarcodeRewardPolicy(new SnapshotId("initiative", PUBLISHED), type, LocalDate.MIN, LocalDate.MAX,
                        BigDecimal.TEN, null, null));
    }

    @Test
    void forwardsEnrollmentTimestampOnlyForOneShotPolicy() {
        when(policies.getPublishedPolicy("initiative")).thenReturn(new BarcodeRewardPolicy(
                new SnapshotId("initiative", PUBLISHED), BeneficiaryType.PF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.TEN, null, 1L));
        OffsetDateTime attempt = OffsetDateTime.parse("2026-12-01T10:00:00Z");
        service.initialize("initiative", "user", null, 42, attempt);
        verify(budgets).initialize(new BeneficiaryBudgetKey("initiative", BeneficiaryType.PF, "user"), 42, attempt);
    }
}
