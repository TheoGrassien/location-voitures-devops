package fr.efrei.reservations;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.springframework.data.annotation.Id;

/**
 * Une réservation de voiture, enregistrée dans la table {@code reservation}.
 * Le prix total est figé à la création, à partir du prix par jour renvoyé par le
 * service cars.
 */
public record Reservation(
        @Id Long id,
        Long carId,
        String carLabel,
        String customerName,
        LocalDate startDate,
        LocalDate endDate,
        long days,
        BigDecimal totalPrice,
        Status status) {

    public enum Status {
        CONFIRMED,
        CANCELLED
    }

    public Reservation withId(Long newId) {
        return new Reservation(newId, carId, carLabel, customerName, startDate, endDate, days,
                totalPrice, status);
    }

    public Reservation cancelled() {
        return new Reservation(id, carId, carLabel, customerName, startDate, endDate, days,
                totalPrice, Status.CANCELLED);
    }
}
