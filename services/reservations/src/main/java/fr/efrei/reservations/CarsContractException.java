package fr.efrei.reservations;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Le service cars a répondu, mais sa réponse ne respecte pas le contrat attendu
 * (champ obligatoire absent, corps vide) : 502 Bad Gateway, plutôt qu'une 500
 * qui laisserait croire à un bug de reservations, ou qu'un calcul faux.
 */
public class CarsContractException extends ResponseStatusException {

    public CarsContractException(Long carId, List<String> missingFields) {
        super(HttpStatus.BAD_GATEWAY, "Réponse invalide du service cars pour la voiture " + carId
                + " : champ(s) absent(s) " + String.join(", ", missingFields));
    }
}
