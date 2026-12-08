package fr.efrei.reservations;

import java.sql.Timestamp;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

/**
 * Pattern outbox, côté écriture : l'événement est enregistré dans la table
 * {@code outbox_event}, dans la même transaction que la réservation.
 *
 * <p>Avant (palier 15), la réservation était enregistrée puis l'événement publié
 * dans RabbitMQ : deux écritures séparées, et une panne entre les deux perdait
 * l'événement. Ici, soit la transaction réussit et la réservation ET son événement
 * sont enregistrés, soit rien ne l'est. {@link OutboxRelay} publie ensuite.
 */
@Component
public class Outbox {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Outbox(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Doit être appelé dans une transaction existante (sinon exception). */
    @Transactional(propagation = Propagation.MANDATORY)
    public ReservationEvent add(String eventType, Reservation reservation) {
        ReservationEvent event = ReservationEvent.of(eventType, reservation);
        jdbc.sql("""
                insert into outbox_event (event_id, event_type, payload, created_at)
                values (?, ?, ?, ?)
                """)
                .params(event.eventId(), eventType, json.writeValueAsString(event),
                        Timestamp.from(event.occurredAt()))
                .update();
        return event;
    }
}
