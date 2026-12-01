package fr.efrei.notifications;

import java.time.Instant;
import java.util.UUID;

/**
 * Message envoyé à un client (simulé : journalisé et consultable via l'API).
 * {@code eventId} relie la notification à l'événement qui l'a déclenchée.
 */
public record Notification(
        UUID eventId,
        String eventType,
        Long reservationId,
        String recipient,
        String message,
        Instant sentAt) {
}
