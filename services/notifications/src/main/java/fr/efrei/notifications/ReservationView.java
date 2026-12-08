package fr.efrei.notifications;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Projection des réservations, propre au service notifications, dans la collection
 * MongoDB {@code reservation_views}.
 *
 * <p>Les événements transportent toute la réservation ; notifications n'en garde que
 * ce qui lui sert à s'adresser au client : qui, quelle voiture, quand, combien, et
 * l'état courant. L'identifiant de la voiture ({@code carId}) et la durée
 * ({@code days}) ne sont pas repris : ils concernent les services cars et
 * reservations. La projection est tenue à jour par les événements
 * (reservation.created, puis reservation.cancelled) et se lit sans appeler
 * reservations : GET /api/notifications/reservations?customer=...
 */
@Document("reservation_views")
public record ReservationView(
        @Id Long reservationId,
        @Indexed String customerName,
        String carLabel,
        LocalDate startDate,
        LocalDate endDate,
        BigDecimal totalPrice,
        String status,
        Instant updatedAt) {
}
