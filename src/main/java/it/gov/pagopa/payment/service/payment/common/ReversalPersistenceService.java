package it.gov.pagopa.payment.service.payment.common;

import it.gov.pagopa.payment.connector.storage.FileStorageClient;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.exception.custom.InternalServerErrorException;
import it.gov.pagopa.payment.exception.custom.TransactionConflictException;
import it.gov.pagopa.payment.repository.PartialReversalCommand;
import it.gov.pagopa.payment.repository.ReversalTransactionRepository;
import it.gov.pagopa.payment.repository.TotalReversalCommand;
import it.gov.pagopa.payment.utils.AuditUtilities;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.Objects;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.GENERIC_ERROR;
import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.TRANSACTION_CONFLICT;

@Service
@RequiredArgsConstructor
public class ReversalPersistenceService {

    private final EntityManager entityManager;
    private final ReversalBudgetService budgetService;
    private final ReversalTransactionRepository repository;
    private final FileStorageClient storage;
    private final AuditUtilities audit;

    @Transactional(transactionManager = "transactionManager", isolation = Isolation.READ_COMMITTED)
    public long persist(ReversalExecutionCommand command) {
        Transaction transaction = entityManager.find(Transaction.class, command.transaction().getId(), LockModeType.PESSIMISTIC_WRITE);
        if (transaction == null) {
            throw conflict();
        }
        entityManager.refresh(transaction, LockModeType.PESSIMISTIC_WRITE);
        if (!Objects.equals(transaction.getTransactionRevision(), command.expectedRevision())
                || !Objects.equals(transaction.getRewardCents(), command.netRewardCents() + command.reversalAmountCents())
                || transaction.getStatus() != command.expectedStatus()) {
            throw conflict();
        }
        if (command.netRewardCents() > 0 && transaction.getPartialReversalAmountCents() != null) {
            throw conflict();
        }

        Reward reward = budgetService.reconcile(command);
        upload(command);
        Transaction updated = command.netRewardCents() > 0
                ? repository.updatePartialReversalAndCreateEvent(new PartialReversalCommand(transaction.getId(),
                    transaction.getInitiativeId(), transaction.getMerchantId(), command.expectedStatus(),
                    command.expectedRevision(), transaction.getRewardCents(), command.reversalAmountCents(),
                    command.creditNoteData(), reward, command.updateDate()))
                : repository.updateTotalReversalAndCreateEvent(new TotalReversalCommand(transaction.getId(),
                    transaction.getInitiativeId(), transaction.getMerchantId(), command.expectedStatus(),
                    command.expectedRevision(), command.reversalAmountCents(), command.destination(),
                    command.creditNoteData(), reward, command.updateDate()));
        audit.logReverseTransaction(command.auditData());
        return updated.getTransactionRevision();
    }

    private void upload(ReversalExecutionCommand command) {
        if (command.file() == null) {
            return;
        }
        try {
            storage.upload(command.file().getInputStream(), command.creditNotePath(), command.file().getContentType());
        } catch (IOException e) {
            throw new InternalServerErrorException(GENERIC_ERROR, "Error uploading credit note file", false, e);
        }
    }

    private TransactionConflictException conflict() {
        return new TransactionConflictException(TRANSACTION_CONFLICT, "Transaction changed while the reversal was in progress");
    }
}
