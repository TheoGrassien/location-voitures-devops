package fr.efrei.reservations;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.rabbitmq.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Côté producteur, reservations ne déclare que l'exchange où il publie.
 * Chaque consommateur déclare et lie lui-même sa propre queue.
 */
@Configuration
public class MessagingConfig {

    public static final String EXCHANGE = "location.events";

    private static final Logger log = LoggerFactory.getLogger(MessagingConfig.class);

    /** Exchange de type topic, durable : il survit au redémarrage de RabbitMQ. */
    @Bean
    TopicExchange locationEvents() {
        return ExchangeBuilder.topicExchange(EXCHANGE).durable(true).build();
    }

    /** Messages en JSON, lisibles par n'importe quel consommateur (et dans l'interface RabbitMQ). */
    @Bean
    MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }

    /**
     * Un message publié alors qu'aucune queue n'est liée à sa clé de routage
     * (consommateur jamais démarré...) est renvoyé par RabbitMQ : on le signale.
     */
    @Bean
    RabbitTemplateCustomizer logUnroutedMessages() {
        return template -> template.setReturnsCallback(returned -> log.warn(
                "Événement {} non routé : aucune queue liée à l'exchange {} pour cette clé ({})",
                returned.getRoutingKey(), returned.getExchange(), returned.getReplyText()));
    }
}
