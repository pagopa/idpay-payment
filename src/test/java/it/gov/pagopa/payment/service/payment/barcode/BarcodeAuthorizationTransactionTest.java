package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BarcodeAuthorizationTransactionTest {

    private static final String PAYMENT_ID = "payment";

    @Mock private EntityManager entityManager;
    @Mock private BeneficiaryBudgetRepository budgets;
    @Mock private BarcodeSpendAllocationRepository allocations;
    @InjectMocks private BarcodeAuthorizationTransaction authorization;

    @Test
    void lockPaymentRejectsMismatchedTransactionCode() {
        var payment = Transaction.builder().id(PAYMENT_ID).trxCode("stored-code").build();
        when(entityManager.find(Transaction.class, PAYMENT_ID)).thenReturn(payment);

        var error = assertThrows(TransactionNotFoundOrExpiredException.class,
                () -> authorization.lockPayment(PAYMENT_ID, "requested-code"));

        assertEquals("Cannot find transaction with trxCode [requested-code]", error.getMessage());
        verify(entityManager).refresh(payment, LockModeType.PESSIMISTIC_WRITE);
        verifyNoInteractions(budgets, allocations);
    }
}
