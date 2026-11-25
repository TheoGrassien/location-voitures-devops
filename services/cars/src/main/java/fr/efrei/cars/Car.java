package fr.efrei.cars;

import java.math.BigDecimal;

/**
 * Une voiture du catalogue de location.
 */
public record Car(
        Long id,
        String brand,
        String model,
        String licensePlate,
        BigDecimal pricePerDay,
        boolean available) {

    public Car withId(Long newId) {
        return new Car(newId, brand, model, licensePlate, pricePerDay, available);
    }

    public Car withAvailable(boolean newAvailable) {
        return new Car(id, brand, model, licensePlate, pricePerDay, newAvailable);
    }
}
