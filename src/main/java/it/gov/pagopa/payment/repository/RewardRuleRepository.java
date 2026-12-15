package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.RewardRule;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

import java.time.Instant;
import java.util.Optional;

public interface RewardRuleRepository extends MongoRepository<RewardRule, String> {

    @Query("{ '_id': ?0, 'updateDate': ?1 }")
    Optional<RewardRule> findPublishedRule(String initiativeId, Instant updateDate);
}
