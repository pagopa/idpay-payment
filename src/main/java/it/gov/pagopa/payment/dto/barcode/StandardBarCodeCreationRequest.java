package it.gov.pagopa.payment.dto.barcode;

import jakarta.validation.constraints.NotBlank;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.deser.std.StdScalarDeserializer;

public record StandardBarCodeCreationRequest(
        @NotBlank String initiativeId,
        @JsonDeserialize(using = VoucherAmountDeserializer.class) Long voucherAmountCents
) {
    public static class VoucherAmountDeserializer extends StdScalarDeserializer<Long> {
        public VoucherAmountDeserializer() {
            super(Long.class);
        }

        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Long.class, "voucherAmountCents must be an integer");
            }
            return parser.getLongValue();
        }
    }
}
