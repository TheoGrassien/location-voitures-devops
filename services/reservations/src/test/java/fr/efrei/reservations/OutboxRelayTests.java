package fr.efrei.reservations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

/**
 * Relais de l'outbox sur la base H2, avec RabbitMQ simulé : un événement n'est
 * marqué publié qu'une fois confirmé par le broker, et reste en attente sinon.
 */
@SpringBootTest(properties = "outbox.relay.enabled=false")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class OutboxRelayTests {

    private static final Reservation RESERVATION = new Reservation(7L, 1L,
            "Renault Clio (AA-123-AA)", "Alice Martin", LocalDate.of(2027, 1, 10),
            LocalDate.of(2027, 1, 13), 3, new BigDecimal("119.70"), Reservation.Status.CONFIRMED);

    @MockitoBean
    private RabbitTemplate rabbit;

    private final RabbitOperations channel = mock(RabbitOperations.class);

    @Autowired
    private Outbox outbox;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JsonMapper json;

    @BeforeEach
    void rabbitRunsTheCallbackOnAChannel() {
        // forme willAnswer(...).given(...) : ne rappelle pas un éventuel stub précédent
        willAnswer(invocation ->
                invocation.<RabbitOperations.OperationsCallback<?>>getArgument(0).doInRabbit(channel))
                .given(rabbit).invoke(any());
    }

    private ReservationEvent write(String type, Reservation reservation) {
        return transaction.execute(status -> outbox.add(type, reservation));
    }

    private long pending() {
        return jdbc.sql("select count(*) from outbox_event where published_at is null")
                .query(Long.class).single();
    }

    @Test
    void publishesPendingEventsInOrderAndMarksThemPublished() {
        ReservationEvent created = write(ReservationEvent.CREATED, RESERVATION);
        ReservationEvent cancelled = write(ReservationEvent.CANCELLED, RESERVATION.cancelled());

        assertThat(relay.publishPending()).isEqualTo(2);

        ArgumentCaptor<Message> messages = ArgumentCaptor.forClass(Message.class);
        verify(channel, times(2)).send(eq(MessagingConfig.EXCHANGE), anyString(), messages.capture());
        verify(channel).waitForConfirmsOrDie(anyLong());
        List<Message> sent = messages.getAllValues();
        assertThat(sent).extracting(m -> m.getMessageProperties().getMessageId())
                .containsExactly(created.eventId().toString(), cancelled.eventId().toString());
        assertThat(sent).extracting(m -> m.getMessageProperties().getContentType())
                .containsOnly("application/json");

        // Le message contient exactement l'événement écrit dans l'outbox
        ReservationEvent received = json.readValue(
                new String(sent.getFirst().getBody(), StandardCharsets.UTF_8), ReservationEvent.class);
        assertThat(received).isEqualTo(created);

        assertThat(pending()).isZero();
        assertThat(relay.publishPending()).isZero();
    }

    @Test
    void keepsEventsPendingWhileRabbitMqIsDown() {
        write(ReservationEvent.CREATED, RESERVATION);
        willThrow(new AmqpConnectException(new ConnectException("connexion refusée")))
                .given(rabbit).invoke(any());

        assertThat(relay.publishPending()).isZero();
        assertThat(pending()).isEqualTo(1);

        // RabbitMQ revient : l'événement part au passage suivant
        rabbitRunsTheCallbackOnAChannel();
        assertThat(relay.publishPending()).isEqualTo(1);
        assertThat(pending()).isZero();
    }

    @Test
    void keepsEventsPendingWhenRabbitMqDoesNotConfirm() {
        write(ReservationEvent.CREATED, RESERVATION);
        willThrow(new AmqpTimeoutException("pas de confirmation"))
                .given(channel).waitForConfirmsOrDie(anyLong());

        assertThat(relay.publishPending()).isZero();
        assertThat(pending()).isEqualTo(1);
    }
}
