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
 * puis met à jour le service cars (REST), et publie un événement (RabbitMQ).
 */
@Service
public class ReservationService {

    private final ReservationRepository repository;
    private final CarsClient cars;
    private final ReservationEventPublisher events;

    public ReservationService(ReservationRepository repository, CarsClient cars,
            ReservationEventPublisher events) {
        this.repository = repository;
        this.cars = cars;
        this.events = events;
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
     * 4. enregistre la réservation ;
     * 5. publie l'événement reservation.created.
     * Si cars ne répond pas, rien n'est enregistré ni publié (503).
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

        Reservation saved = repository.save(new Reservation(null, car.id(), car.label(),
                request.customerName(), request.startDate(), request.endDate(), days,
                totalPrice, Reservation.Status.CONFIRMED));
        events.publish(ReservationEvent.CREATED, saved);
        return saved;
    }

    /** Annule la réservation, rend la voiture disponible dans cars et publie reservation.cancelled. */
    public Reservation cancel(Long id) {
        Reservation reservation = get(id);
        if (reservation.status() == Reservation.Status.CANCELLED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "La réservation " + id + " est déjà annulée");
        }
        cars.setAvailability(reservation.carId(), true);
        Reservation cancelled = repository.save(reservation.cancelled());
        events.publish(ReservationEvent.CANCELLED, cancelled);
        return cancelled;
    }
}
