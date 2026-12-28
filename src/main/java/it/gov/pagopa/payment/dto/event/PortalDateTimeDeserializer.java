package it.gov.pagopa.payment.dto.event;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/**
 * Deserializes the portal {@code updateDate} in both formats the live contract can carry: an ISO
 * offset date-time (the portal asyncapi example, e.g. {@code 2024-04-10T07:41:38.644+02:00}) and an
 * ISO local date-time without offset — what the portal actually publishes, since the initiative
 * entity carries a {@code LocalDateTime} and is sent as-is (the merchant consumer models the same
 * field as {@code LocalDateTime}). Offset-less timestamps are interpreted in the agreed zone
 * ({@code Europe/Rome}, the zone every other Payment time computation uses); offset-bearing ones
 * are taken as-is. Anything else fails the parse: the projection classifies it as MALFORMED and
 * alerts, never silently guessing.
 */
public class PortalDateTimeDeserializer extends StdDeserializer<OffsetDateTime> {

    private static final ZoneId AGREED_ZONE = ZoneId.of("Europe/Rome");

    public PortalDateTimeDeserializer() {
        super(OffsetDateTime.class);
    }

    @Override
    public OffsetDateTime deserialize(JsonParser p, DeserializationContext ctxt) {
        String value = p.getValueAsString();
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException offsetBearing) {
            try {
                return LocalDateTime.parse(value).atZone(AGREED_ZONE).toOffsetDateTime();
            } catch (DateTimeParseException local) {
                throw local;
            }
        }
    }
}