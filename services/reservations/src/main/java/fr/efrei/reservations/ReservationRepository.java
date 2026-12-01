package fr.efrei.reservations;

import java.util.List;
import java.util.Optional;

/**
 * Stockage des réservations. Implémentation en mémoire pour l'instant ;
 * une base de données la remplacera au palier 16.
 */
public interface ReservationRepository {

    List<Reservation> findAll();

    Optional<Reservation> findById(Long id);

    Reservation save(Reservation reservation);
}
