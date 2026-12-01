package fr.efrei.reservations;

import java.time.LocalDate;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.FutureOrPresent;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Corps des requêtes acceptées par l'API.
 */
public final class ReservationRequests {

    private ReservationRequests() {
    }

    /** Corps de POST /api/reservations. La date de fin est exclue : du 10 au 12 = 2 jours. */
    public record CreateReservation(
            @NotNull Long carId,
            @NotBlank String customerName,
            @NotNull @FutureOrPresent LocalDate startDate,
            @NotNull LocalDate endDate) {

        @AssertTrue(message = "la date de fin doit être après la date de début")
        public boolean isPeriodValid() {
            return startDate == null || endDate == null || endDate.isAfter(startDate);
        }
    }
}
