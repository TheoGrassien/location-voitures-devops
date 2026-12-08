package fr.efrei.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * Parcours complet avec un vrai RabbitMQ et un vrai MongoDB, lancés dans Docker
 * (Testcontainers). Ignoré si Docker est absent.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms",
        "spring.rabbitmq.listener.simple.retry.multiplier=1"})
@DirtiesContext
class RabbitMqIntegrationTests {

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:4.1-alpine");

    @Container
    @ServiceConnection
    static MongoDBContainer mongodb = new MongoDBContainer("mongo:8.0");

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private AmqpAdmin admin;

    @Autowired
    private NotificationService notifications;

    @BeforeEach
    void purgeQueues() {
        admin.purgeQueue(MessagingConfig.QUEUE, false);
        admin.purgeQueue(MessagingConfig.DEAD_LETTER_QUEUE, false);
    }

    private static Message json(String body) {
        return MessageBuilder.withBody(body.getBytes())
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .build();
    }

    private static String createdEvent(UUID eventId) {
        return """
                {"eventId":"%s","eventType":"reservation.created","eventVersion":1,
                 "occurredAt":"2026-12-01T10:00:00Z",
                 "data":{"reservationId":1,"carId":1,"carLabel":"Renault Clio (AA-123-AA)",
                         "customerName":"Alice Martin","startDate":"2027-01-10",
                         "endDate":"2027-01-13","days":3,"totalPrice":119.70,
                         "status":"CONFIRMED"}}
                """.formatted(eventId);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("délai dépassé").isBefore(deadline);
            Thread.sleep(100);
        }
    }

    private long countFor(UUID eventId) {
        return notifications.findAll().stream().filter(n -> n.eventId().equals(eventId)).count();
    }

    @Test
    void aPublishedEventBecomesANotificationEvenIfDeliveredTwice() throws Exception {
        UUID eventId = UUID.randomUUID();

        rabbit.send(MessagingConfig.EXCHANGE, "reservation.created", json(createdEvent(eventId)));
        rabbit.send(MessagingConfig.EXCHANGE, "reservation.created", json(createdEvent(eventId)));

        await(() -> countFor(eventId) == 1 && queueDepth(MessagingConfig.QUEUE) == 0);
        Thread.sleep(500);
        assertThat(countFor(eventId)).isEqualTo(1);
    }

    @Test
    void anUnreadableMessageEndsUpInTheDeadLetterQueue() throws Exception {
        rabbit.send(MessagingConfig.EXCHANGE, "reservation.created", json("{ceci n'est pas du JSON"));

        await(() -> queueDepth(MessagingConfig.DEAD_LETTER_QUEUE) == 1);
    }

    @Test
    void anUnknownEventVersionEndsUpInTheDeadLetterQueue() throws Exception {
        rabbit.send(MessagingConfig.EXCHANGE, "reservation.created",
                json(createdEvent(UUID.randomUUID()).replace("\"eventVersion\":1", "\"eventVersion\":2")));

        await(() -> queueDepth(MessagingConfig.DEAD_LETTER_QUEUE) == 1);
    }

    private long queueDepth(String queue) {
        var info = admin.getQueueInfo(queue);
        return info == null ? -1 : info.getMessageCount();
    }
}
