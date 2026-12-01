package fr.efrei.reservations;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Une réservation de voiture. Le prix total est figé à la création, à partir du
 * prix par jour renvoyé par le service cars.
 */
public record Reservation(
        Long id,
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
