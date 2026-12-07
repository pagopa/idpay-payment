package it.gov.pagopa.payment.configuration;

import lombok.Data;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(BarcodeBudgetOwnershipProperties.class)
public class AppConfigurationProperties {

    @Configuration
    @ConfigurationProperties(prefix = "app.extended-transactions")
    @Data
    public static class ExtendedTransactions {
        int staleMinutesThreshold;
        int sendExpiredSendBatchSize;
        int updateBatchSize;
    }

    @Configuration
    @ConfigurationProperties(prefix = "app.reward-batch-impact")
    @Data
    public static class RewardBatchImpact {
        private Eligibility eligibility = new Eligibility();

        @Data
        public static class Eligibility {
            private boolean enabled;
        }
    }

}
