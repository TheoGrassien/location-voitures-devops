package fr.efrei.cars;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Même API, mais sur un vrai PostgreSQL (celui de Kubernetes) lancé dans Docker :
 * vérifie que les migrations Flyway et les requêtes passent sur PostgreSQL, pas
 * seulement sur H2. Ignoré si Docker n'est pas disponible.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PostgresIntegrationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private MockMvc mvc;

    @Test
    void storesCarsInPostgres() throws Exception {
        mvc.perform(get("/api/cars"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(4)))
                .andExpect(jsonPath("$[0].pricePerDay").value(39.90));

        mvc.perform(post("/api/cars")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"brand":"Fiat","model":"500","licensePlate":"pg-001-pg","pricePerDay":35}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.licensePlate").value("PG-001-PG"));
        mvc.perform(post("/api/cars")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"brand":"Fiat","model":"500","licensePlate":"PG-001-PG","pricePerDay":35}
                                """))
                .andExpect(status().isConflict());

        mvc.perform(patch("/api/cars/2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"available\":false}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/cars").param("available", "false"))
                .andExpect(jsonPath("$", hasSize(2)));
    }
}
