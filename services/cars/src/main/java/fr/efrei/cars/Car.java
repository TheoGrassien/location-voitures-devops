package fr.efrei.cars;

import java.math.BigDecimal;

import org.springframework.data.annotation.Id;

/**
 * Une voiture du catalogue de location, enregistrée dans la table {@code car}.
 *
 * <p>Spring Data JDBC lit et écrit directement ce record : un {@code id} nul signifie
 * « nouvelle voiture » (INSERT, la base attribue l'identifiant puis Spring appelle
 * {@link #withId}), sinon c'est une mise à jour (UPDATE).
 */
public record Car(
        @Id Long id,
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
