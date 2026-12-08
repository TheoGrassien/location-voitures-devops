package fr.efrei.notifications;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Transforme les événements de réservation en messages pour les clients et tient à
 * jour la projection des réservations, le tout dans MongoDB. L'envoi (e-mail,
 * SMS...) est simulé : le message est journalisé et consultable via l'API.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final int SUPPORTED_VERSION = 1;

    private final MongoTemplate mongo;
    private final Clock clock;

    public NotificationService(MongoTemplate mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    /**
     * Traite un événement. Idempotent : RabbitMQ (et le relais de l'outbox côté
     * reservations) garantissent une livraison « au moins une fois », un même
     * événement peut donc arriver deux fois. Les deux écritures le supportent :
     * <ol>
     *   <li>la projection est mise à jour par un upsert qui donne le même résultat
     *       si on le rejoue ;</li>
     *   <li>la notification a pour {@code _id} l'eventId : le second exemplaire est
     *       refusé par MongoDB et ignoré.</li>
     * </ol>
     * Dans cet ordre, un arrêt entre les deux étapes est rattrapé par la nouvelle
     * livraison du message (non acquitté).
     *
     * @return la notification envoyée, ou celle déjà envoyée pour un doublon
     * @throws AmqpRejectAndDontRequeueException pour un événement qu'aucune nouvelle
     *         tentative ne pourra traiter (incomplet, type ou version inconnus) : il
     *         part directement en dead-letter queue
     */
    public Notification handle(ReservationEvent event) {
        if (event == null || event.eventId() == null || event.data() == null) {
            throw new AmqpRejectAndDontRequeueException("Événement incomplet : " + event);
        }
        if (event.eventVersion() != SUPPORTED_VERSION) {
            throw new AmqpRejectAndDontRequeueException("Version " + event.eventVersion()
                    + " de " + event.eventType() + " non prise en charge");
        }
        String message = NotificationMessages.messageFor(event);

        updateProjection(event);

        Notification notification = new Notification(event.eventId(), event.eventType(),
                event.data().reservationId(), event.data().customerName(), message,
                Instant.now(clock));
        try {
            mongo.insert(notification);
        } catch (DuplicateKeyException alreadySent) {
            log.info("Événement {} déjà traité (eventId={}) : doublon ignoré",
                    event.eventType(), event.eventId());
            return mongo.findById(event.eventId(), Notification.class);
        }
        log.info("Notification envoyée à {} : {}", notification.recipient(), notification.message());
        return notification;
    }

    /**
     * Met à jour la réservation dans la projection, en la créant si besoin (upsert).
     * Une réservation annulée le reste : si reservation.cancelled arrive avant
     * reservation.created (nouvelle tentative de livraison...), created ne remet pas
     * le statut à CONFIRMED, car il ne fixe le statut qu'à la création du document.
     */
    private void updateProjection(ReservationEvent event) {
        ReservationEvent.Data r = event.data();
        Update update = new Update()
                .set("customerName", r.customerName())
                .set("carLabel", r.carLabel())
                .set("startDate", r.startDate())
                .set("endDate", r.endDate())
                .set("totalPrice", r.totalPrice())
                .set("updatedAt", Instant.now(clock));
        if (ReservationEvent.CANCELLED.equals(event.eventType())) {
            update.set("status", "CANCELLED");
        } else {
            update.setOnInsert("status", r.status());
        }
        mongo.upsert(query(where("_id").is(r.reservationId())), update, ReservationView.class);
    }

    /** Notifications envoyées, la plus récente en premier. */
    public List<Notification> findAll() {
        return mongo.find(new Query().with(Sort.by(Sort.Direction.DESC, "sentAt")),
                Notification.class);
    }

    /** Réservations de la projection, éventuellement filtrées sur le nom du client. */
    public List<ReservationView> findReservations(String customerName) {
        Query query = customerName == null
                ? new Query()
                : query(where("customerName").is(customerName));
        return mongo.find(query.with(Sort.by(Sort.Direction.DESC, "_id")), ReservationView.class);
    }
}
