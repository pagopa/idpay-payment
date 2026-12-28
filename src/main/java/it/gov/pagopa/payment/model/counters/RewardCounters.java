package it.gov.pagopa.payment.model.counters;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@Data
@EqualsAndHashCode(callSuper = true)
@AllArgsConstructor
@NoArgsConstructor
@SuperBuilder
public class RewardCounters extends Counters {
    private boolean exhaustedBudget;
    private Long initiativeBudgetCents;
    private long version;
    /** Budget the beneficiary can still spend; set only when Payment owns the budget */
    private Long availableCents;
    /** Total reward captured on the budget; set only when Payment owns the budget */
    private Long capturedCents;
    /** Unspent budget returned to the initiative; set only when Payment owns the budget */
    private Long releasedCents;
}
