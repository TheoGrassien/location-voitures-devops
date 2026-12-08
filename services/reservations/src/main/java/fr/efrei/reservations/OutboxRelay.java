package fr.efrei.reservations;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pattern outbox, côté publication : envoie dans RabbitMQ les événements de la
 * table {@code outbox_event} pas encore publiés, dans l'ordre où ils ont été écrits.
 *
 * <p>Garanties :
 * <ul>
 *   <li>un événement n'est marqué publié qu'après la confirmation de RabbitMQ
 *       (publisher confirm) ; si RabbitMQ est en panne, il reste en attente et
 *       part au passage suivant : aucun événement n'est perdu ;</li>
 *   <li>en contrepartie, un événement peut partir deux fois (confirmation reçue,
 *       puis panne avant l'enregistrement de published_at) : c'est la livraison
 *       « au moins une fois », et le consommateur ignore les doublons grâce à
 *       l'eventId, enregistré une fois pour toutes dans l'outbox ;</li>
 *   <li>avec plusieurs réplicas, les lignes lues sont verrouillées
 *       ({@code FOR UPDATE}) : un seul relais publie un lot donné, les autres
 *       attendent puis ne trouvent plus rien à publier. Les événements partent
 *       donc un lot après l'autre, dans l'ordre.</li>
 * </ul>
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH_SIZE = 50;
    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final JdbcClient jdbc;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public OutboxRelay(JdbcClient jdbc, RabbitTemplate rabbit, TransactionTemplate transaction,
            Clock clock) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.transaction = transaction;
        this.clock = clock;
    }

    record PendingEvent(long id, UUID eventId, String eventType, String payload) {
    }

    /** @return le nombre d'événements publiés lors de ce passage */
    public int publishPending() {
        Integer published = transaction.execute(status -> {
            List<PendingEvent> batch = jdbc.sql("""
                    select id, event_id, event_type, payload
                    from outbox_event
                    where published_at is null
                    order by id
                    fetch first %d rows only
                    for update
                    """.formatted(BATCH_SIZE))
                    .query(PendingEvent.class)
                    .list();
            if (batch.isEmpty()) {
                return 0;
            }
            try {
                send(batch);
            } catch (AmqpException e) {
                log.warn("RabbitMQ indisponible, {} événement(s) en attente dans l'outbox : {}",
                        batch.size(), e.getMessage());
                return 0;
            }
            Timestamp now = Timestamp.from(clock.instant());
            for (PendingEvent event : batch) {
                jdbc.sql("update outbox_event set published_at = ? where id = ?")
                        .params(now, event.id())
                        .update();
                log.info("Événement {} publié (eventId={})", event.eventType(), event.eventId());
            }
            return batch.size();
        });
        return published == null ? 0 : published;
    }

    /** Envoie le lot sur un même canal, puis attend que RabbitMQ confirme chaque message. */
    private void send(List<PendingEvent> batch) {
        rabbit.invoke(operations -> {
            for (PendingEvent event : batch) {
                operations.send(MessagingConfig.EXCHANGE, event.eventType(), toMessage(event));
            }
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT.toMillis());
            return null;
        });
    }

    private static Message toMessage(PendingEvent event) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setMessageId(event.eventId().toString());
        properties.setType(event.eventType());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        return new Message(event.payload().getBytes(StandardCharsets.UTF_8), properties);
    }
}
