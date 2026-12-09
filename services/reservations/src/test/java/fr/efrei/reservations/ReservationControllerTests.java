package fr.efrei.reservations;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.client.ResourceAccessException;

/**
 * Tests de l'API sur la base H2 en mémoire, avec le service cars simulé (mock de
 * CarsClient). Le relais de l'outbox est arrêté : on vérifie les événements
 * enregistrés dans la table outbox_event, sans RabbitMQ.
 */
@SpringBootTest(properties = "outbox.relay.enabled=false")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ReservationControllerTests {

    private static final Car CLIO =
            new Car(1L, "Renault", "Clio", "AA-123-AA", new BigDecimal("39.90"), true);
    private static final Car TESLA =
            new Car(3L, "Tesla", "Model 3", "CC-789-CC", new BigDecimal("89.00"), false);

    private static final LocalDate START = LocalDate.now().plusDays(1);
    private static final LocalDate END = START.plusDays(3);

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private CarsClient cars;

    @Autowired
    private JdbcClient jdbc;

    /** Types des événements en attente dans l'outbox, dans l'ordre d'écriture. */
    private List<String> outboxEvents() {
        return jdbc.sql("select event_type from outbox_event order by id")
                .query(String.class).list();
    }

    private List<Long> lockedCars() {
        return jdbc.sql("select car_id from active_car_reservation").query(Long.class).list();
    }

    private ResultActions reserve(long carId, LocalDate start, LocalDate end) throws Exception {
        return mvc.perform(post("/api/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"carId":%d,"customerName":"Alice Martin","startDate":"%s","endDate":"%s"}
                        """.formatted(carId, start, end)));
    }

    @Test
    void createsAReservationAndMarksTheCarRented() throws Exception {
        given(cars.findCar(1L)).willReturn(Optional.of(CLIO));

        reserve(1, START, END)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/reservations/1"))
                .andExpect(jsonPath("$.carLabel").value("Renault Clio (AA-123-AA)"))
                .andExpect(jsonPath("$.days").value(3))
                .andExpect(jsonPath("$.totalPrice").value(119.70))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        verify(cars).setAvailability(1L, false);
        assertThat(outboxEvents()).containsExactly(ReservationEvent.CREATED);
        assertThat(lockedCars()).containsExactly(1L);

        mvc.perform(get("/api/reservations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(get("/api/reservations/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerName").value("Alice Martin"));
    }

    @Test
    void refusesACarAlreadyRented() throws Exception {
        given(cars.findCar(3L)).willReturn(Optional.of(TESLA));

        reserve(3, START, END)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("déjà louée")));

        verify(cars, never()).setAvailability(anyLong(), anyBoolean());
        assertThat(outboxEvents()).isEmpty();
    }

    /**
     * cars dit « disponible » les deux fois (deux réplicas qui lisent en même temps,
     * ou cars pas encore à jour) : c'est le verrou en base qui refuse la seconde.
     */
    @Test
    void refusesASecondActiveReservationOfTheSameCar() throws Exception {
        given(cars.findCar(1L)).willReturn(Optional.of(CLIO));

        reserve(1, START, END).andExpect(status().isCreated());
        reserve(1, START.plusDays(10), END.plusDays(10))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("déjà louée")));

        mvc.perform(get("/api/reservations")).andExpect(jsonPath("$", hasSize(1)));
        assertThat(outboxEvents()).containsExactly(ReservationEvent.CREATED);
    }

    @Test
    void refusesAnUnknownCar() throws Exception {
        given(cars.findCar(999L)).willReturn(Optional.empty());

        reserve(999, START, END)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value("Voiture 999 introuvable"));
    }

    @Test
    void rejectsInvalidRequestsWithoutCallingCars() throws Exception {
        reserve(1, START, START)                                              // fin = début
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("la date de fin doit être après")));
        reserve(1, START.minusDays(5), END).andExpect(status().isBadRequest()); // début passé
        mvc.perform(post("/api/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"carId\":1}"))
                .andExpect(status().isBadRequest());

        verify(cars, never()).findCar(anyLong());
    }

    @Test
    void answers503WhenCarsIsDown() throws Exception {
        given(cars.findCar(1L)).willThrow(
                new CarsUnavailableException(new ResourceAccessException("connexion refusée")));

        reserve(1, START, END)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail", containsString("cars ne répond pas")));

        mvc.perform(get("/api/reservations")).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void answers502WhenCarsBreaksTheContract() throws Exception {
        given(cars.findCar(1L)).willThrow(new CarsContractException(1L, List.of("pricePerDay")));

        reserve(1, START, END)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.detail", containsString("pricePerDay")));

        mvc.perform(get("/api/reservations")).andExpect(jsonPath("$", hasSize(0)));
        assertThat(outboxEvents()).isEmpty();
    }

    @Test
    void doesNotSaveTheReservationIfTheCarCannotBeMarkedRented() throws Exception {
        given(cars.findCar(1L)).willReturn(Optional.of(CLIO));
        willThrow(new CarsUnavailableException(new ResourceAccessException("timeout")))
                .given(cars).setAvailability(1L, false);

        reserve(1, START, END).andExpect(status().isServiceUnavailable());

        // Transaction annulée : ni réservation, ni verrou, ni événement
        mvc.perform(get("/api/reservations")).andExpect(jsonPath("$", hasSize(0)));
        assertThat(lockedCars()).isEmpty();
        assertThat(outboxEvents()).isEmpty();
    }

    @Test
    void cancelsAReservationAndFreesTheCar() throws Exception {
        given(cars.findCar(1L)).willReturn(Optional.of(CLIO));
        reserve(1, START, END).andExpect(status().isCreated());

        mvc.perform(post("/api/reservations/1/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        verify(cars).setAvailability(1L, true);
        assertThat(outboxEvents())
                .containsExactly(ReservationEvent.CREATED, ReservationEvent.CANCELLED);
        assertThat(lockedCars()).isEmpty();

        mvc.perform(post("/api/reservations/1/cancel")).andExpect(status().isConflict());
        mvc.perform(post("/api/reservations/42/cancel")).andExpect(status().isNotFound());

        // La voiture libérée peut être réservée à nouveau
        reserve(1, START, END).andExpect(status().isCreated());
    }

    @Test
    void exposesHealthForKubernetes() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }
}
