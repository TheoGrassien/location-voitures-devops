package fr.efrei.reservations;

import java.math.BigDecimal;

/**
 * Une voiture telle que renvoyée par le service cars (GET /api/cars/{id}).
 * Copie locale du contrat : les deux services ne partagent pas de code.
 */
public record Car(
        Long id,
        String brand,
        String model,
        String licensePlate,
        BigDecimal pricePerDay,
        // Boolean et non boolean : un champ absent reste null et se détecte, au lieu
        // de valoir false (la voiture paraîtrait louée)
        Boolean available) {

    /** Libellé lisible, recopié dans la réservation : « Renault Clio (AA-123-AA) ». */
    public String label() {
        return brand + " " + model + " (" + licensePlate + ")";
    }
}
