package fr.efrei.notifications;

import java.time.format.DateTimeFormatter;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;

/** Texte des messages envoyés aux clients, selon le type d'événement. */
final class NotificationMessages {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private NotificationMessages() {
    }

    /**
     * @throws AmqpRejectAndDontRequeueException pour un type d'événement inconnu :
     *         aucune nouvelle tentative ne pourra le traiter
     */
    static String messageFor(ReservationEvent event) {
        ReservationEvent.Data r = event.data();
        return switch (event.eventType()) {
            case ReservationEvent.CREATED -> "Bonjour %s, votre réservation n°%d est confirmée : %s du %s au %s (%d jours), %s €."
                    .formatted(r.customerName(), r.reservationId(), r.carLabel(),
                            DATE.format(r.startDate()), DATE.format(r.endDate()), r.days(),
                            r.totalPrice().toPlainString().replace('.', ','));
            case ReservationEvent.CANCELLED -> "Bonjour %s, votre réservation n°%d (%s du %s au %s) est annulée."
                    .formatted(r.customerName(), r.reservationId(), r.carLabel(),
                            DATE.format(r.startDate()), DATE.format(r.endDate()));
            default -> throw new AmqpRejectAndDontRequeueException(
                    "Type d'événement inconnu : " + event.eventType());
        };
    }
}
