package fr.efrei.reservations;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Verrou « une seule réservation active par voiture », porté par la table
 * {@code active_car_reservation} (clé primaire = identifiant de la voiture).
 *
 * <p>La disponibilité lue dans cars ne suffit pas : avec deux réplicas, deux
 * requêtes peuvent lire « disponible » au même instant. C'est la base qui tranche.
 * Les deux méthodes s'exécutent dans la transaction de la réservation (MANDATORY) :
 * si la réservation est annulée (rollback), le verrou l'est aussi.
 */
@Component
public class CarLocks {

    private final JdbcClient jdbc;

    public CarLocks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false si la voiture a déjà une réservation active */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lock(long carId, long reservationId) {
        try {
            jdbc.sql("insert into active_car_reservation (car_id, reservation_id) values (?, ?)")
                    .params(carId, reservationId)
                    .update();
            return true;
        } catch (DuplicateKeyException alreadyReserved) {
            return false;
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void release(long reservationId) {
        jdbc.sql("delete from active_car_reservation where reservation_id = ?")
                .param(reservationId)
                .update();
    }
}
