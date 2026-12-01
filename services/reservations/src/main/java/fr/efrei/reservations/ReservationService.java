package fr.efrei.reservations;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Règles métier des réservations. Chaque réservation ou annulation interroge
 * puis met à jour le service cars.
 */
@Service
public class ReservationService {

    private final ReservationRepository repository;
    private final CarsClient cars;

    public ReservationService(ReservationRepository repository, CarsClient cars) {
        this.repository = repository;
        this.cars = cars;
    }

    public List<Reservation> findAll() {
        return repository.findAll();
    }

    public Reservation get(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Réservation " + id + " introuvable"));
    }

    /**
     * 1. demande la voiture à cars (existe ? disponible ? prix ?) ;
     * 2. calcule le prix total ;
     * 3. marque la voiture louée dans cars ;
     * 4. enregistre la réservation.
     * Si cars ne répond pas, rien n'est enregistré (503).
     */
    public Reservation create(ReservationRequests.CreateReservation request) {
        Car car = cars.findCar(request.carId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "Voiture " + request.carId() + " introuvable"));
        if (!car.available()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "La voiture " + car.label() + " est déjà louée");
        }

        long days = ChronoUnit.DAYS.between(request.startDate(), request.endDate());
        BigDecimal totalPrice = car.pricePerDay()
                .multiply(BigDecimal.valueOf(days))
                .setScale(2, RoundingMode.HALF_UP);

        cars.setAvailability(car.id(), false);

        return repository.save(new Reservation(null, car.id(), car.label(),
                request.customerName(), request.startDate(), request.endDate(), days,
                totalPrice, Reservation.Status.CONFIRMED));
    }

    /** Annule la réservation et rend la voiture disponible dans cars. */
    public Reservation cancel(Long id) {
        Reservation reservation = get(id);
        if (reservation.status() == Reservation.Status.CANCELLED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "La réservation " + id + " est déjà annulée");
        }
        cars.setAvailability(reservation.carId(), true);
        return repository.save(reservation.cancelled());
    }
}
