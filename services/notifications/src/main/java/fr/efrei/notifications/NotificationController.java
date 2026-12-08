package fr.efrei.notifications;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    /** Notifications envoyées aux clients, la plus récente en premier. */
    @GetMapping
    public List<Notification> list() {
        return notifications.findAll();
    }

    /**
     * Projection des réservations connue de notifications (sans appel à reservations),
     * éventuellement pour un seul client : ?customer=Alice Martin.
     */
    @GetMapping("/reservations")
    public List<ReservationView> reservations(@RequestParam(required = false) String customer) {
        return notifications.findReservations(customer);
    }
}
