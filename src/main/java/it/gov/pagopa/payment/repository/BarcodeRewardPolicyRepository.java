package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.BarcodeRewardPolicy;

public interface BarcodeRewardPolicyRepository {

    BarcodeRewardPolicy getPublishedPolicy(String initiativeId);
}
