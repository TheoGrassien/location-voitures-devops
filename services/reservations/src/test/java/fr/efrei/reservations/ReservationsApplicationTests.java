package fr.efrei.reservations;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "outbox.relay.enabled=false")
class ReservationsApplicationTests {

    @Test
    void contextLoads() {
    }
}
