package fr.efrei.reservations;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Règles métier des réservations. Chaque réservation ou annulation interroge puis
 * met à jour le service cars (REST), et enregistre un événement dans l'outbox,
 * publié ensuite dans RabbitMQ par {@link OutboxRelay}.
 *
 * <p>Tout se passe dans une transaction : si une étape échoue (voiture déjà
 * réservée, cars injoignable...), rien n'est enregistré, ni la réservation, ni le
 * verrou de la voiture, ni l'événement.
 */
@Service
public class ReservationService {

    private final ReservationRepository repository;
    private final CarLocks carLocks;
    private final Outbox outbox;
    private final CarsClient cars;

    public ReservationService(ReservationRepository repository, CarLocks carLocks, Outbox outbox,
            CarsClient cars) {
        this.repository = repository;
        this.carLocks = carLocks;
        this.outbox = outbox;
        this.cars = cars;
    }

    @Transactional(readOnly = true)
    public List<Reservation> findAll() {
        return repository.findAllByOrderById();
    }

    @Transactional(readOnly = true)
    public Reservation get(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Réservation " + id + " introuvable"));
    }

    /**
     * 1. demande la voiture à cars (existe ? disponible ? prix ?) ;
     * 2. calcule le prix total ;
     * 3. enregistre la réservation et pose le verrou de la voiture (refus si une
     *    autre réservation active existe, même créée à l'instant par un autre réplica) ;
     * 4. enregistre l'événement reservation.created dans l'outbox ;
     * 5. marque la voiture louée dans cars, en dernier : si cars ne répond pas,
     *    la transaction est annulée et rien n'est enregistré (503).
     */
    @Transactional
    public Reservation create(ReservationRequests.CreateReservation request) {
        Car car = cars.findCar(request.carId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "Voiture " + request.carId() + " introuvable"));
        if (!car.available()) {
            throw alreadyRented(car);
        }

        long days = ChronoUnit.DAYS.between(request.startDate(), request.endDate());
        BigDecimal totalPrice = car.pricePerDay()
                .multiply(BigDecimal.valueOf(days))
                .setScale(2, RoundingMode.HALF_UP);

        Reservation saved = repository.save(new Reservation(null, car.id(), car.label(),
                request.customerName(), request.startDate(), request.endDate(), days,
                totalPrice, Reservation.Status.CONFIRMED));
        if (!carLocks.lock(car.id(), saved.id())) {
            throw alreadyRented(car);
        }
        outbox.add(ReservationEvent.CREATED, saved);
        cars.setAvailability(car.id(), false);
        return saved;
    }

    /**
     * Annule la réservation, libère le verrou de la voiture, enregistre l'événement
     * reservation.cancelled dans l'outbox et rend la voiture disponible dans cars.
     */
    @Transactional
    public Reservation cancel(Long id) {
        Reservation reservation = get(id);
        if (repository.markCancelled(id) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "La réservation " + id + " est déjà annulée");
        }
        Reservation cancelled = reservation.cancelled();
        carLocks.release(id);
        outbox.add(ReservationEvent.CANCELLED, cancelled);
        cars.setAvailability(reservation.carId(), true);
        return cancelled;
    }

    private static ResponseStatusException alreadyRented(Car car) {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "La voiture " + car.label() + " est déjà louée");
    }
}
