package fr.efrei.notifications;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Démarrage de l'application et API HTTP, sans broker ni base : consommateur non
 * démarré, service simulé, MongoDB retiré de la readiness, et pas de création des
 * index au démarrage (elle exige un MongoDB joignable).
 */
@SpringBootTest(properties = {
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "spring.data.mongodb.auto-index-creation=false",
        "management.endpoint.health.group.readiness.include=readinessState"})
@AutoConfigureMockMvc
class NotificationsApplicationTests {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private NotificationService notifications;

    @Test
    void listsNotifications() throws Exception {
        given(notifications.findAll()).willReturn(List.of());

        mvc.perform(get("/api/notifications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    void listsTheReservationsProjectionOfACustomer() throws Exception {
        given(notifications.findReservations("Alice Martin")).willReturn(List.of(
                new ReservationView(1L, "Alice Martin", "Renault Clio (AA-123-AA)",
                        LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 13),
                        new BigDecimal("119.70"), "CONFIRMED", Instant.now())));

        mvc.perform(get("/api/notifications/reservations").param("customer", "Alice Martin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reservationId").value(1))
                .andExpect(jsonPath("$[0].status").value("CONFIRMED"))
                .andExpect(jsonPath("$[0].carId").doesNotExist());
    }

    @Test
    void exposesHealthForKubernetes() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }
}
