package fr.efrei.reservations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/** Vérifie le contenu publié et la tolérance à une panne de RabbitMQ, sans broker réel. */
class ReservationEventPublisherTests {

    private static final Reservation RESERVATION = new Reservation(7L, 1L,
            "Renault Clio (AA-123-AA)", "Alice Martin", LocalDate.of(2027, 1, 10),
            LocalDate.of(2027, 1, 13), 3, new BigDecimal("119.70"),
            Reservation.Status.CONFIRMED);

    private RabbitTemplate rabbit;
    private RabbitOperations operations;
    private ReservationEventPublisher publisher;

    @BeforeEach
    void setUp() {
        rabbit = mock(RabbitTemplate.class);
        operations = mock(RabbitOperations.class);
        // invoke() exécute le callback avec un canal dédié : ici, le mock "operations"
        given(rabbit.invoke(any())).willAnswer(invocation -> invocation
                .<RabbitOperations.OperationsCallback<?>>getArgument(0).doInRabbit(operations));
        publisher = new ReservationEventPublisher(rabbit);
    }

    @Test
    void publishesTheEventAndWaitsForTheBrokerConfirm() {
        publisher.publish(ReservationEvent.CREATED, RESERVATION);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(operations).convertAndSend(eq("location.events"), eq("reservation.created"),
                payload.capture(), any(MessagePostProcessor.class));
        verify(operations).waitForConfirmsOrDie(anyLong());

        ReservationEvent event = (ReservationEvent) payload.getValue();
        assertThat(event.eventId()).isNotNull();
        assertThat(event.eventType()).isEqualTo("reservation.created");
        assertThat(event.eventVersion()).isEqualTo(1);
        assertThat(event.data().reservationId()).isEqualTo(7L);
        assertThat(event.data().customerName()).isEqualTo("Alice Martin");
        assertThat(event.data().totalPrice()).isEqualByComparingTo("119.70");
        assertThat(event.data().status()).isEqualTo("CONFIRMED");
    }

    @Test
    void doesNotFailTheReservationWhenRabbitMqIsDown() {
        willThrow(new AmqpConnectException(new RuntimeException("refusé"))).given(rabbit).invoke(any());

        assertThatNoException().isThrownBy(
                () -> publisher.publish(ReservationEvent.CANCELLED, RESERVATION));
    }
}
