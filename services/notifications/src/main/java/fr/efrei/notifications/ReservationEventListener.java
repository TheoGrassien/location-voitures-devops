package fr.efrei.notifications;

import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Consommateur de la queue notifications.reservation-events. Le message JSON est
 * converti en ReservationEvent ; si le traitement réussit, Spring acquitte le
 * message, sinon il le retente puis l'envoie en dead-letter queue.
 */
@Component
public class ReservationEventListener {

    private final NotificationService notifications;

    public ReservationEventListener(NotificationService notifications) {
        this.notifications = notifications;
    }

    @RabbitListener(queues = MessagingConfig.QUEUE)
    public void onReservationEvent(ReservationEvent event) {
        notifications.handle(event);
    }
}
