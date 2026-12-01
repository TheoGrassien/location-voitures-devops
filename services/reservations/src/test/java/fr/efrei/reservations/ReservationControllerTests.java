package fr.efrei.reservations;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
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
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.client.ResourceAccessException;

/**
 * Tests de l'API, avec le service cars et RabbitMQ simulés
 * (CarsClient et ReservationEventPublisher remplacés par des mocks).
 */
@SpringBootTest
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

    @MockitoBean
    private ReservationEventPublisher events;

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
        verify(events).publish(eq(ReservationEvent.CREATED),
                argThat(r -> r.id() == 1L && r.status() == Reservation.Status.CONFIRMED));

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
        verify(events, never()).publish(anyString(), any());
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
    void doesNotSaveTheReservationIfTheCarCannotBeMarkedRented() throws Exception {
        given(cars.findCar(1L)).willReturn(Optional.of(CLIO));
        willThrow(new CarsUnavailableException(new ResourceAccessException("timeout")))
                .given(cars).setAvailability(1L, false);

        reserve(1, START, END).andExpect(status().isServiceUnavailable());

        mvc.perform(get("/api/reservations")).andExpect(jsonPath("$", hasSize(0)));
        verify(events, never()).publish(anyString(), any());
    }

    @Test
    void cancelsAReservationAndFreesTheCar() throws Exception {
        given(cars.findCar(1L)).willReturn(Optional.of(CLIO));
        reserve(1, START, END).andExpect(status().isCreated());

        mvc.perform(post("/api/reservations/1/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        verify(cars).setAvailability(1L, true);
        verify(events).publish(eq(ReservationEvent.CANCELLED),
                argThat(r -> r.id() == 1L && r.status() == Reservation.Status.CANCELLED));

        mvc.perform(post("/api/reservations/1/cancel")).andExpect(status().isConflict());
        mvc.perform(post("/api/reservations/42/cancel")).andExpect(status().isNotFound());
    }

    @Test
    void exposesHealthForKubernetes() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }
}
