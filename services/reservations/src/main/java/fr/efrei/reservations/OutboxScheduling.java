package fr.efrei.reservations;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Lance le relais de l'outbox à intervalle régulier (toutes les secondes par défaut).
 * Désactivable avec {@code outbox.relay.enabled=false} (tests).
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxScheduling {

    private static final Logger log = LoggerFactory.getLogger(OutboxScheduling.class);

    private final OutboxRelay relay;

    public OutboxScheduling(OutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${outbox.relay.interval-ms:1000}")
    void publishPendingEvents() {
        try {
            relay.publishPending();
        } catch (RuntimeException e) {
            // Base indisponible... : les événements restent dans l'outbox, nouvel essai au passage suivant
            log.warn("Relais de l'outbox en échec, nouvel essai dans un instant : {}", e.getMessage());
        }
    }
}
