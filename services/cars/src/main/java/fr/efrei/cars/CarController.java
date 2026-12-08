package fr.efrei.cars;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.relational.core.conversion.DbActionExecutionException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/cars")
public class CarController {

    private final CarRepository repository;

    public CarController(CarRepository repository) {
        this.repository = repository;
    }

    /** Liste les voitures, éventuellement filtrées sur la disponibilité (?available=true). */
    @GetMapping
    public List<Car> list(@RequestParam(required = false) Boolean available) {
        return available == null
                ? repository.findAllByOrderById()
                : repository.findByAvailableOrderById(available);
    }

    @GetMapping("/{id}")
    public Car get(@PathVariable Long id) {
        return findOr404(id);
    }

    @PostMapping
    public ResponseEntity<Car> create(@Valid @RequestBody CarRequests.CreateCar request) {
        Car car = request.toCar();
        if (repository.findByLicensePlate(car.licensePlate()).isPresent()) {
            throw duplicatePlate(car);
        }
        Car created;
        try {
            created = repository.save(car);
        } catch (DbActionExecutionException e) {
            // Création simultanée de la même immatriculation : la contrainte d'unicité
            // de la table a refusé la seconde, après la vérification ci-dessus.
            if (e.getCause() instanceof DuplicateKeyException) {
                throw duplicatePlate(car);
            }
            throw e;
        }
        return ResponseEntity.created(URI.create("/api/cars/" + created.id())).body(created);
    }

    /** Change la disponibilité d'une voiture (louée / rendue). */
    @PatchMapping("/{id}")
    public Car updateAvailability(@PathVariable Long id,
            @Valid @RequestBody CarRequests.UpdateAvailability request) {
        Car car = findOr404(id);
        return repository.save(car.withAvailable(request.available()));
    }

    private static ResponseStatusException duplicatePlate(Car car) {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "Une voiture avec l'immatriculation " + car.licensePlate() + " existe déjà");
    }

    private Car findOr404(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Voiture " + id + " introuvable"));
    }
}
