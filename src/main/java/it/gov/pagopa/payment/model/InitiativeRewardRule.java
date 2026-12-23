package it.gov.pagopa.payment.model;

import it.gov.pagopa.payment.enums.RewardValueType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class InitiativeRewardRule {
    private RewardValueType rewardValueType;
    private BigDecimal rewardValue;
}
