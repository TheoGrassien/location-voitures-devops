package fr.efrei.cars;

import java.util.List;
import java.util.Optional;

import org.springframework.data.repository.ListCrudRepository;

/**
 * Accès à la table {@code car}. Spring Data JDBC génère l'implémentation et le SQL
 * à partir du nom des méthodes (findByAvailableOrderById → WHERE available = ? ORDER BY id).
 */
public interface CarRepository extends ListCrudRepository<Car, Long> {

    List<Car> findAllByOrderById();

    List<Car> findByAvailableOrderById(boolean available);

    Optional<Car> findByLicensePlate(String licensePlate);
}
