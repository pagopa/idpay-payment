package it.gov.pagopa.payment.service.payment.common;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ReversalExecutionService {

    private final ReversalPersistenceService persistenceService;

    long executePartialReversal(ReversalExecutionCommand command) {
        return persistenceService.persist(command);
    }

    long executeTotalReversal(ReversalExecutionCommand command) {
        return persistenceService.persist(command);
    }

}
