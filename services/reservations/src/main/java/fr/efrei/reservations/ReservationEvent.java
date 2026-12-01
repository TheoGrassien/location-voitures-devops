package fr.efrei.reservations;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Événement publié dans RabbitMQ à chaque changement d'une réservation.
 *
 * <p>Contrat versionné : l'enveloppe (identifiant, type, version, date) est commune
 * à tous les événements ; {@code data} est la photo de la réservation au moment du
 * changement. L'identifiant {@code eventId} est unique et stable : un consommateur
 * s'en sert pour ignorer un message reçu deux fois.
 *
 * <p>Types publiés (= clés de routage dans l'exchange {@code location.events}) :
 * <ul>
 *   <li>{@code reservation.created} : une voiture vient d'être réservée ;</li>
 *   <li>{@code reservation.cancelled} : une réservation vient d'être annulée.</li>
 * </ul>
 */
public record ReservationEvent(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        Data data) {

    public static final String CREATED = "reservation.created";
    public static final String CANCELLED = "reservation.cancelled";
    public static final int VERSION = 1;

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

    public static ReservationEvent of(String eventType, Reservation reservation) {
        return new ReservationEvent(UUID.randomUUID(), eventType, VERSION, Instant.now(),
                new Data(reservation.id(), reservation.carId(), reservation.carLabel(),
                        reservation.customerName(), reservation.startDate(),
                        reservation.endDate(), reservation.days(), reservation.totalPrice(),
                        reservation.status().name()));
    }
}
