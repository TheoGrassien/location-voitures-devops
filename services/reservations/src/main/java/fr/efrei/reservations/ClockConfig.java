package fr.efrei.reservations;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {

    /** Horloge injectée, remplaçable dans les tests. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
