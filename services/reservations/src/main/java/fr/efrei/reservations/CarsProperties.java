package fr.efrei.reservations;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration de l'appel au service cars (préfixe "cars" dans application.properties). */
@ConfigurationProperties("cars")
public record CarsProperties(URI url, Duration connectTimeout, Duration readTimeout) {
}
