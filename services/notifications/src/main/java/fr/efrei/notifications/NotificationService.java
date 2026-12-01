package fr.efrei.notifications;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.stereotype.Service;

/**
 * Transforme les événements de réservation en messages pour les clients.
 * L'envoi (e-mail, SMS...) est simulé : le message est journalisé et conservé
 * en mémoire, consultable via GET /api/notifications.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final int SUPPORTED_VERSION = 1;

    /** Notifications envoyées, indexées par l'identifiant de l'événement d'origine. */
    private final Map<UUID, Notification> sent = new ConcurrentHashMap<>();
    private final Clock clock;

    public NotificationService(Clock clock) {
        this.clock = clock;
    }

    /**
     * Traite un événement. Idempotent : RabbitMQ garantit « au moins une » livraison,
     * un même événement peut donc arriver deux fois (consommateur arrêté avant
     * l'acquittement...). Le second exemplaire est reconnu à son eventId et ignoré.
     *
     * @return la notification envoyée, ou celle déjà envoyée pour un doublon
     * @throws AmqpRejectAndDontRequeueException pour un événement qu'aucune nouvelle
     *         tentative ne pourra traiter (type ou version inconnus) : il part
     *         directement en dead-letter queue
     */
    public Notification handle(ReservationEvent event) {
        if (event == null || event.eventId() == null || event.data() == null) {
            throw new AmqpRejectAndDontRequeueException("Événement incomplet : " + event);
        }
        if (event.eventVersion() != SUPPORTED_VERSION) {
            throw new AmqpRejectAndDontRequeueException("Version " + event.eventVersion()
                    + " de " + event.eventType() + " non prise en charge");
        }
        Notification already = sent.get(event.eventId());
        if (already != null) {
            log.info("Événement {} déjà traité (eventId={}) : doublon ignoré",
                    event.eventType(), event.eventId());
            return already;
        }

        Notification notification = new Notification(event.eventId(), event.eventType(),
                event.data().reservationId(), event.data().customerName(), messageFor(event),
                Instant.now(clock));
        Notification previous = sent.putIfAbsent(event.eventId(), notification);
        if (previous != null) {
            return previous;
        }
        log.info("Notification envoyée à {} : {}", notification.recipient(), notification.message());
        return notification;
    }

    /** Notifications envoyées, la plus récente en premier. */
    public List<Notification> findAll() {
        return sent.values().stream()
                .sorted(Comparator.comparing(Notification::sentAt).reversed())
                .toList();
    }

    private static String messageFor(ReservationEvent event) {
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
