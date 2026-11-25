package fr.efrei.cars;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Repository;

@Repository
public class InMemoryCarRepository implements CarRepository {

    private final Map<Long, Car> cars = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    public InMemoryCarRepository() {
        save(new Car(null, "Renault", "Clio", "AA-123-AA", new BigDecimal("39.90"), true));
        save(new Car(null, "Peugeot", "308", "BB-456-BB", new BigDecimal("49.90"), true));
        save(new Car(null, "Tesla", "Model 3", "CC-789-CC", new BigDecimal("89.00"), false));
        save(new Car(null, "Toyota", "Yaris Hybride", "DD-012-DD", new BigDecimal("44.50"), true));
    }

    @Override
    public List<Car> findAll() {
        return cars.values().stream()
                .sorted(Comparator.comparing(Car::id))
                .toList();
    }

    @Override
    public Optional<Car> findById(Long id) {
        return Optional.ofNullable(cars.get(id));
    }

    @Override
    public Optional<Car> findByLicensePlate(String licensePlate) {
        return cars.values().stream()
                .filter(car -> car.licensePlate().equalsIgnoreCase(licensePlate))
                .findFirst();
    }

    @Override
    public Car save(Car car) {
        Car toSave = car.id() == null ? car.withId(sequence.incrementAndGet()) : car;
        cars.put(toSave.id(), toSave);
        return toSave;
    }
}
