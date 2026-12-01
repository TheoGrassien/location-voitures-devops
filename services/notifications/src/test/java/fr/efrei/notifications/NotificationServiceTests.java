package fr.efrei.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;

class NotificationServiceTests {

    private final NotificationService service = new NotificationService(
            Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC));

    private static ReservationEvent event(String type, int version) {
        return new ReservationEvent(UUID.randomUUID(), type, version, Instant.now(),
                new ReservationEvent.Data(1L, 1L, "Renault Clio (AA-123-AA)", "Alice Martin",
                        LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 13), 3,
                        new BigDecimal("119.70"), "CONFIRMED"));
    }

    @Test
    void confirmsAReservation() {
        Notification notification = service.handle(event(ReservationEvent.CREATED, 1));

        assertThat(notification.recipient()).isEqualTo("Alice Martin");
        assertThat(notification.message()).isEqualTo(
                "Bonjour Alice Martin, votre réservation n°1 est confirmée : Renault Clio "
                        + "(AA-123-AA) du 10/01/2027 au 13/01/2027 (3 jours), 119,70 €.");
        assertThat(service.findAll()).hasSize(1);
    }

    @Test
    void announcesACancellation() {
        Notification notification = service.handle(event(ReservationEvent.CANCELLED, 1));

        assertThat(notification.message()).isEqualTo("Bonjour Alice Martin, votre réservation "
                + "n°1 (Renault Clio (AA-123-AA) du 10/01/2027 au 13/01/2027) est annulée.");
    }

    @Test
    void ignoresAnEventReceivedTwice() {
        ReservationEvent event = event(ReservationEvent.CREATED, 1);

        Notification first = service.handle(event);
        Notification second = service.handle(event);

        assertThat(second).isSameAs(first);
        assertThat(service.findAll()).hasSize(1);
    }

    @Test
    void rejectsWithoutRetryWhatItCannotUnderstand() {
        assertThatThrownBy(() -> service.handle(event("reservation.paid", 1)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> service.handle(event(ReservationEvent.CREATED, 2)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(service.findAll()).isEmpty();
    }
}
