package fr.efrei.reservations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Vérifie les requêtes HTTP envoyées à cars et l'interprétation de ses réponses. */
class CarsClientTests {

    private MockRestServiceServer server;
    private CarsClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://cars:8080");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new CarsClient(builder.build());
    }

    @Test
    void readsACar() {
        server.expect(requestTo("http://cars:8080/api/cars/1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"id":1,"brand":"Renault","model":"Clio","licensePlate":"AA-123-AA",
                         "pricePerDay":39.90,"available":true}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.findCar(1L)).hasValueSatisfying(car -> {
            assertThat(car.label()).isEqualTo("Renault Clio (AA-123-AA)");
            assertThat(car.pricePerDay()).isEqualByComparingTo(new BigDecimal("39.90"));
            assertThat(car.available()).isTrue();
        });
        server.verify();
    }

    @Test
    void returnsEmptyWhenCarsAnswers404() {
        server.expect(requestTo("http://cars:8080/api/cars/999")).andRespond(withResourceNotFound());

        assertThat(client.findCar(999L)).isEmpty();
    }

    @Test
    void wrapsServerErrors() {
        server.expect(requestTo("http://cars:8080/api/cars/1")).andRespond(withServerError());

        assertThatThrownBy(() -> client.findCar(1L)).isInstanceOf(CarsUnavailableException.class);
    }

    @Test
    void rejectsACarWithoutPriceInsteadOfComputingAWrongTotal() {
        // Champ renommé côté cars : le contrat n'est plus respecté
        server.expect(requestTo("http://cars:8080/api/cars/1"))
                .andRespond(withSuccess("""
                        {"id":1,"brand":"Renault","model":"Clio","licensePlate":"AA-123-AA",
                         "dailyPrice":39.90,"available":true}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.findCar(1L))
                .isInstanceOf(CarsContractException.class)
                .hasMessageContaining("pricePerDay");
    }

    @Test
    void rejectsACarWithoutAvailabilityInsteadOfAssumingItIsRented() {
        server.expect(requestTo("http://cars:8080/api/cars/1"))
                .andRespond(withSuccess("""
                        {"id":1,"brand":"Renault","model":"Clio","licensePlate":"AA-123-AA",
                         "pricePerDay":39.90}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.findCar(1L))
                .isInstanceOf(CarsContractException.class)
                .hasMessageContaining("available");
    }

    @Test
    void sendsTheAvailabilityPatch() {
        server.expect(requestTo("http://cars:8080/api/cars/1"))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(content().json("{\"available\":false}"))
                .andRespond(withSuccess());

        client.setAvailability(1L, false);
        server.verify();
    }
}
