package fr.efrei.cars;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Corps des requêtes acceptées par l'API.
 */
public final class CarRequests {

    private CarRequests() {
    }

    /** Corps de POST /api/cars. Une nouvelle voiture est disponible par défaut. */
    public record CreateCar(
            @NotBlank String brand,
            @NotBlank String model,
            @NotBlank String licensePlate,
            @NotNull @DecimalMin(value = "0.0", inclusive = false) BigDecimal pricePerDay,
            Boolean available) {

        Car toCar() {
            return new Car(null, brand, model, licensePlate.toUpperCase(), pricePerDay,
                    available == null || available);
        }
    }

    /** Corps de PATCH /api/cars/{id}. */
    public record UpdateAvailability(@NotNull Boolean available) {
    }
}
