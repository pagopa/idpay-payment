package it.gov.pagopa.payment.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.util.CollectionUtils;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class TrxFiltersDTO {

    public static final List<String> PROCESSED_ALLOWED_STATUSES = List.of(
            "REWARDED", "CANCELLED", "REFUNDED", "INVOICED", "REVOKED"
    );

    public static final List<String> REWARDED_ALLOWED_STATUSES = List.of(
            "AUTHORIZED", "CAPTURED", "REVOKED"
    );

    public static final List<String> POINT_OF_SALE_ALLOWED_STATUSES = List.of(
            "AUTHORIZED", "CAPTURED"
    );

    private List<String> statuses;
    private String productGtin;
    private String trxCode;
    private String merchantId;
    private String initiativeId;
    private String fiscalCode;
    private String userId;
    private String pointOfSaleId;

    public String getStatus() {
        return !CollectionUtils.isEmpty(statuses) ? statuses.getFirst() : null;
    }
}
