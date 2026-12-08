package fr.efrei.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;

/** Texte des messages, sans base ni broker. */
class NotificationMessagesTests {

    static ReservationEvent event(String type, int version) {
        return new ReservationEvent(UUID.randomUUID(), type, version, Instant.now(),
                new ReservationEvent.Data(1L, 1L, "Renault Clio (AA-123-AA)", "Alice Martin",
                        LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 13), 3,
                        new BigDecimal("119.70"), "CONFIRMED"));
    }

    @Test
    void confirmsAReservation() {
        assertThat(NotificationMessages.messageFor(event(ReservationEvent.CREATED, 1))).isEqualTo(
                "Bonjour Alice Martin, votre réservation n°1 est confirmée : Renault Clio "
                        + "(AA-123-AA) du 10/01/2027 au 13/01/2027 (3 jours), 119,70 €.");
    }

    @Test
    void announcesACancellation() {
        assertThat(NotificationMessages.messageFor(event(ReservationEvent.CANCELLED, 1)))
                .isEqualTo("Bonjour Alice Martin, votre réservation n°1 (Renault Clio "
                        + "(AA-123-AA) du 10/01/2027 au 13/01/2027) est annulée.");
    }

    @Test
    void rejectsAnUnknownEventType() {
        assertThatThrownBy(() -> NotificationMessages.messageFor(event("reservation.paid", 1)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }
}
