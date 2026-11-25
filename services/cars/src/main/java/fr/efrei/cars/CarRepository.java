package fr.efrei.cars;

import java.util.List;
import java.util.Optional;

/**
 * Accès aux voitures. L'implémentation actuelle est en mémoire ;
 * au palier 16 elle sera remplacée par un repository Spring Data.
 */
public interface CarRepository {

    List<Car> findAll();

    Optional<Car> findById(Long id);

    Optional<Car> findByLicensePlate(String licensePlate);

    Car save(Car car);
}
