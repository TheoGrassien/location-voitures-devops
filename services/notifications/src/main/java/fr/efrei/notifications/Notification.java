package fr.efrei.notifications;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Message envoyé à un client (simulé : journalisé et consultable via l'API),
 * enregistré dans la collection MongoDB {@code notifications}.
 *
 * <p>L'identifiant du document ({@code _id}) est l'eventId de l'événement qui l'a
 * déclenchée : MongoDB refuse un second document avec le même {@code _id}, ce qui
 * rend le traitement idempotent, même avec plusieurs réplicas du service.
 */
@Document("notifications")
public record Notification(
        @Id UUID eventId,
        String eventType,
        Long reservationId,
        String recipient,
        String message,
        @Indexed Instant sentAt) {
}
