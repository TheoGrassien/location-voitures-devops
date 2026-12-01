package fr.efrei.reservations;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Le service cars est injoignable, trop lent, ou a renvoyé une erreur inattendue : 503. */
public class CarsUnavailableException extends ResponseStatusException {

    public CarsUnavailableException(Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "Le service cars ne répond pas, réessayez plus tard",
                cause);
    }
}
