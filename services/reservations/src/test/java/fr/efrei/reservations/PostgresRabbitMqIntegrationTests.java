package fr.efrei.reservations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import tools.jackson.databind.json.JsonMapper;

/**
 * Le service sur un vrai PostgreSQL et un vrai RabbitMQ, lancés dans Docker
 * (Testcontainers) ; seul le service cars est simulé. Ignoré si Docker est absent.
 * Le contexte Spring est fermé à la fin de la classe, avant l'arrêt des conteneurs,
 * pour que le relais de l'outbox ne tourne pas sur une base arrêtée.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "outbox.relay.interval-ms=100")
@DirtiesContext
class PostgresRabbitMqIntegrationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:4.1-alpine");

    private static final Car CLIO =
            new Car(1L, "Renault", "Clio", "AA-123-AA", new BigDecimal("39.90"), true);
    private static final Car PEUGEOT =
            new Car(2L, "Peugeot", "308", "BB-456-BB", new BigDecimal("49.90"), true);

    @MockitoBean
    private CarsClient cars;

    @Autowired
    private ReservationService reservations;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private AmqpAdmin admin;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private JsonMapper json;

    private static ReservationRequests.CreateReservation request(long carId, String customer) {
        LocalDate start = LocalDate.now().plusDays(1);
        return new ReservationRequests.CreateReservation(carId, customer, start, start.plusDays(3));
    }

    /**
     * Deux réservations simultanées de la même voiture, cars répondant
     * « disponible » aux deux : une seule doit réussir. La mise à jour de cars est
     * ralentie pour que les deux transactions se chevauchent vraiment.
     */
    @Test
    void twoSimultaneousReservationsOfTheSameCarCannotBothSucceed() throws Exception {
        given(cars.findCar(1L)).willReturn(Optional.of(CLIO));
        willAnswer(invocation -> {
            Thread.sleep(500);
            return null;
        }).given(cars).setAvailability(anyLong(), anyBoolean());

        Callable<Reservation> reserve = () -> reservations.create(request(1L, "Client concurrent"));
        List<Future<Reservation>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            results.add(pool.submit(reserve));
            results.add(pool.submit(reserve));
        }

        int succeeded = 0;
        int conflicts = 0;
        for (Future<Reservation> result : results) {
            try {
                result.get();
                succeeded++;
            } catch (ExecutionException e) {
                assertThat(e.getCause()).isInstanceOf(ResponseStatusException.class);
                assertThat(((ResponseStatusException) e.getCause()).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT);
                conflicts++;
            }
        }
        assertThat(succeeded).isEqualTo(1);
        assertThat(conflicts).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from reservation where car_id = 1")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theOutboxRelayPublishesTheEventToRabbitMq() throws Exception {
        Queue queue = new Queue("test.reservation-events", false, true, true);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue)
                .to(new TopicExchange(MessagingConfig.EXCHANGE)).with("reservation.*"));
        given(cars.findCar(2L)).willReturn(Optional.of(PEUGEOT));

        Reservation reservation = reservations.create(request(2L, "Bob Durand"));

        Message message = rabbit.receive(queue.getName(), 10_000);
        assertThat(message).as("événement reçu dans RabbitMQ").isNotNull();
        ReservationEvent event = json.readValue(
                new String(message.getBody(), StandardCharsets.UTF_8), ReservationEvent.class);
        assertThat(event.eventType()).isEqualTo(ReservationEvent.CREATED);
        assertThat(event.data().reservationId()).isEqualTo(reservation.id());
        assertThat(event.data().customerName()).isEqualTo("Bob Durand");
        assertThat(message.getMessageProperties().getMessageId())
                .isEqualTo(event.eventId().toString());

        // L'eventId du message est celui enregistré dans l'outbox, désormais marqué publié
        assertThat(jdbc.sql("select published_at is not null from outbox_event where event_id = ?")
                .param(event.eventId()).query(Boolean.class).single()).isTrue();
    }
}
