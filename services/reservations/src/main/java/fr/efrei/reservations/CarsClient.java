package fr.efrei.reservations;

import java.util.Map;
import java.util.Optional;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Appels REST au service cars. C'est le seul endroit qui connaît son API.
 */
@Component
public class CarsClient {

    private final RestClient rest;

    public CarsClient(RestClient carsRestClient) {
        this.rest = carsRestClient;
    }

    /** GET /api/cars/{id} : la voiture, ou vide si cars répond 404. */
    public Optional<Car> findCar(Long id) {
        try {
            return Optional.ofNullable(rest.get()
                    .uri("/api/cars/{id}", id)
                    .retrieve()
                    .body(Car.class));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw new CarsUnavailableException(e);
        }
    }

    /** PATCH /api/cars/{id} : marque la voiture louée (false) ou rendue (true). */
    public void setAvailability(Long id, boolean available) {
        try {
            rest.patch()
                    .uri("/api/cars/{id}", id)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("available", available))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw new CarsUnavailableException(e);
        }
    }
}
