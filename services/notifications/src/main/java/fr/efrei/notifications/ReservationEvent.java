package fr.efrei.notifications;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Événement de réservation tel que publié par le service reservations.
 * Copie locale du contrat (version 1) : les services ne partagent pas de code.
 */
public record ReservationEvent(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        Data data) {

    public static final String CREATED = "reservation.created";
    public static final String CANCELLED = "reservation.cancelled";

    public record Data(
            Long reservationId,
            Long carId,
            String carLabel,
            String customerName,
            LocalDate startDate,
            LocalDate endDate,
            long days,
            BigDecimal totalPrice,
            String status) {
    }
}
