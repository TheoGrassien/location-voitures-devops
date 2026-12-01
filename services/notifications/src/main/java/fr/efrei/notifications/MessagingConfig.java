package fr.efrei.notifications;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topologie RabbitMQ du consommateur notifications, déclarée au démarrage :
 *
 * <pre>
 * location.events (topic) ──reservation.*──▶ notifications.reservation-events
 *                                                   │ message en échec définitif
 *                                                   ▼
 * location.events.dlx (direct) ──notifications──▶ notifications.reservation-events.dlq
 * </pre>
 *
 * Une queue durable par consommateur : si notifications est arrêté, les événements
 * s'accumulent dans sa queue et sont traités à son retour.
 */
@Configuration
public class MessagingConfig {

    public static final String EXCHANGE = "location.events";
    public static final String QUEUE = "notifications.reservation-events";
    public static final String DEAD_LETTER_EXCHANGE = "location.events.dlx";
    public static final String DEAD_LETTER_QUEUE = QUEUE + ".dlq";
    private static final String DEAD_LETTER_ROUTING_KEY = "notifications";

    /** Même déclaration que chez le producteur (reservations) : déclarer deux fois est sans effet. */
    @Bean
    TopicExchange locationEvents() {
        return ExchangeBuilder.topicExchange(EXCHANGE).durable(true).build();
    }

    @Bean
    Queue reservationEventsQueue() {
        return QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(DEAD_LETTER_ROUTING_KEY)
                .build();
    }

    /** Tous les événements de réservation : reservation.created, reservation.cancelled... */
    @Bean
    Binding reservationEventsBinding() {
        return BindingBuilder.bind(reservationEventsQueue()).to(locationEvents()).with("reservation.*");
    }

    @Bean
    DirectExchange deadLetterExchange() {
        return ExchangeBuilder.directExchange(DEAD_LETTER_EXCHANGE).durable(true).build();
    }

    @Bean
    Queue deadLetterQueue() {
        return QueueBuilder.durable(DEAD_LETTER_QUEUE).build();
    }

    @Bean
    Binding deadLetterBinding() {
        return BindingBuilder.bind(deadLetterQueue()).to(deadLetterExchange())
                .with(DEAD_LETTER_ROUTING_KEY);
    }

    @Bean
    MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
