package fr.efrei.reservations;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Publie les événements de réservation dans l'exchange {@code location.events}.
 */
@Component
public class ReservationEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ReservationEventPublisher.class);
    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final RabbitTemplate rabbit;

    public ReservationEventPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    /**
     * Publie l'événement et attend la confirmation de RabbitMQ (publisher confirm) :
     * quand la méthode rend la main sans erreur, le broker a pris le message en charge.
     *
     * <p>Une panne de RabbitMQ ne fait pas échouer la réservation, déjà enregistrée et
     * déjà répercutée sur cars : l'événement est alors perdu et l'erreur journalisée.
     * C'est la limite de la « double écriture » ; le pattern outbox, avec la base de
     * données, la supprimera.
     */
    public void publish(String eventType, Reservation reservation) {
        ReservationEvent event = ReservationEvent.of(eventType, reservation);
        try {
            rabbit.invoke(operations -> {
                operations.convertAndSend(MessagingConfig.EXCHANGE, eventType, event, message -> {
                    message.getMessageProperties().setMessageId(event.eventId().toString());
                    message.getMessageProperties().setType(eventType);
                    message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                    return message;
                });
                operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT.toMillis());
                return null;
            });
            log.info("Événement {} publié (eventId={}, réservation {})",
                    eventType, event.eventId(), reservation.id());
        } catch (AmqpException e) {
            log.error("Événement {} NON publié (eventId={}, réservation {}) : {}",
                    eventType, event.eventId(), reservation.id(), e.getMessage());
        }
    }
}
