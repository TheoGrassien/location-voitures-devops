package fr.efrei.notifications;

import static fr.efrei.notifications.NotificationMessagesTests.event;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.mongodb.test.autoconfigure.DataMongoTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * Notifications et projection sur un vrai MongoDB lancé dans Docker
 * (Testcontainers). Ignoré si Docker est absent.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataMongoTest
@Import({NotificationService.class, NotificationServiceTests.FixedClock.class})
class NotificationServiceTests {

    @Container
    @ServiceConnection
    static MongoDBContainer mongodb = new MongoDBContainer("mongo:8.0");

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Autowired
    private NotificationService service;

    @Autowired
    private MongoTemplate mongo;

    @BeforeEach
    void emptyCollections() {
        mongo.dropCollection(Notification.class);
        mongo.dropCollection(ReservationView.class);
    }

    @Test
    void storesTheNotificationAndTheProjection() {
        Notification notification = service.handle(event(ReservationEvent.CREATED, 1));

        assertThat(notification.recipient()).isEqualTo("Alice Martin");
        assertThat(service.findAll()).containsExactly(notification);

        assertThat(service.findReservations("Alice Martin")).singleElement().satisfies(view -> {
            assertThat(view.reservationId()).isEqualTo(1L);
            assertThat(view.carLabel()).isEqualTo("Renault Clio (AA-123-AA)");
            assertThat(view.totalPrice()).isEqualByComparingTo(new BigDecimal("119.70"));
            assertThat(view.status()).isEqualTo("CONFIRMED");
        });
        assertThat(service.findReservations("Bob Durand")).isEmpty();
    }

    @Test
    void theProjectionKeepsOnlyTheFieldsNotificationsNeeds() {
        service.handle(event(ReservationEvent.CREATED, 1));

        var stored = mongo.getCollection("reservation_views").find().first();
        assertThat(stored.keySet()).containsExactlyInAnyOrder("_id", "customerName", "carLabel",
                "startDate", "endDate", "totalPrice", "status", "updatedAt");
    }

    @Test
    void ignoresAnEventReceivedTwice() {
        ReservationEvent event = event(ReservationEvent.CREATED, 1);

        Notification first = service.handle(event);
        Notification second = service.handle(event);

        assertThat(second).isEqualTo(first);
        assertThat(service.findAll()).hasSize(1);
        assertThat(service.findReservations(null)).hasSize(1);
    }

    @Test
    void aCancellationUpdatesTheProjection() {
        service.handle(event(ReservationEvent.CREATED, 1));
        service.handle(event(ReservationEvent.CANCELLED, 1));

        assertThat(service.findAll()).hasSize(2);
        assertThat(service.findReservations(null)).singleElement()
                .extracting(ReservationView::status).isEqualTo("CANCELLED");
    }

    @Test
    void aLateCreatedEventDoesNotReopenACancelledReservation() {
        service.handle(event(ReservationEvent.CANCELLED, 1));
        service.handle(event(ReservationEvent.CREATED, 1));

        assertThat(service.findReservations(null)).singleElement()
                .extracting(ReservationView::status).isEqualTo("CANCELLED");
    }

    @Test
    void rejectsWithoutRetryWhatItCannotUnderstand() {
        assertThatThrownBy(() -> service.handle(event("reservation.paid", 1)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> service.handle(event(ReservationEvent.CREATED, 2)))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(service.findAll()).isEmpty();
        assertThat(service.findReservations(null)).isEmpty();
    }
}
