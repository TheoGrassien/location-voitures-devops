package fr.efrei.reservations;

import java.util.List;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.ListCrudRepository;

/** Accès à la table {@code reservation}, implémenté par Spring Data JDBC. */
public interface ReservationRepository extends ListCrudRepository<Reservation, Long> {

    List<Reservation> findAllByOrderById();

    /**
     * Passe la réservation à CANCELLED si elle est encore CONFIRMED, en une seule
     * requête. Deux annulations simultanées (deux réplicas) ne peuvent pas réussir
     * toutes les deux : la seconde trouve la ligne déjà annulée et renvoie 0.
     *
     * @return 1 si la réservation a été annulée, 0 si elle l'était déjà
     */
    @Modifying
    @Query("update reservation set status = 'CANCELLED' where id = :id and status = 'CONFIRMED'")
    int markCancelled(Long id);
}
