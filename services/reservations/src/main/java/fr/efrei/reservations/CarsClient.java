package fr.efrei.reservations;

import java.util.ArrayList;
import java.util.List;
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

    /**
     * GET /api/cars/{id} : la voiture, ou vide si cars répond 404.
     * Une réponse qui ne respecte pas le contrat lève {@link CarsContractException} (502).
     */
    public Optional<Car> findCar(Long id) {
        Car car;
        try {
            car = rest.get()
                    .uri("/api/cars/{id}", id)
                    .retrieve()
                    .body(Car.class);
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw new CarsUnavailableException(e);
        }
        List<String> missing = missingFields(car);
        if (!missing.isEmpty()) {
            throw new CarsContractException(id, missing);
        }
        return Optional.of(car);
    }

    /** Champs dont reservations a besoin : sans eux, le prix ou le libellé seraient faux. */
    private static List<String> missingFields(Car car) {
        if (car == null) {
            return List.of("(corps vide)");
        }
        List<String> missing = new ArrayList<>();
        if (car.id() == null) {
            missing.add("id");
        }
        if (car.brand() == null) {
            missing.add("brand");
        }
        if (car.model() == null) {
            missing.add("model");
        }
        if (car.licensePlate() == null) {
            missing.add("licensePlate");
        }
        if (car.pricePerDay() == null) {
            missing.add("pricePerDay");
        }
        if (car.available() == null) {
            missing.add("available");
        }
        return missing;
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
