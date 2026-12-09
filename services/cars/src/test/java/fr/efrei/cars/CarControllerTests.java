package fr.efrei.cars;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CarControllerTests {

    @Autowired
    private MockMvc mvc;

    @Test
    void listsTheStartingCars() throws Exception {
        mvc.perform(get("/api/cars"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(5)))
                .andExpect(jsonPath("$[0].brand").value("Renault"));
    }

    @Test
    void filtersOnAvailability() throws Exception {
        mvc.perform(get("/api/cars").param("available", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].model").value("Model 3"));
    }

    @Test
    void getsOneCarOrReturns404() throws Exception {
        mvc.perform(get("/api/cars/2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.licensePlate").value("BB-456-BB"));
        mvc.perform(get("/api/cars/999"))
                .andExpect(status().isNotFound());
    }

    @Test
    void createsACar() throws Exception {
        mvc.perform(post("/api/cars")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"brand":"Fiat","model":"500","licensePlate":"ee-345-ee","pricePerDay":35}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/cars/5"))
                .andExpect(jsonPath("$.id").value(5))
                .andExpect(jsonPath("$.licensePlate").value("EE-345-EE"))
                .andExpect(jsonPath("$.available").value(true));
    }

    @Test
    void rejectsAnInvalidOrDuplicateCar() throws Exception {
        mvc.perform(post("/api/cars")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"brand":"","model":"500","licensePlate":"ZZ-000-ZZ","pricePerDay":-1}
                                """))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/cars")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"brand":"Renault","model":"Clio","licensePlate":"AA-123-AA","pricePerDay":39.9}
                                """))
                .andExpect(status().isConflict());
    }

    @Test
    void changesAvailability() throws Exception {
        mvc.perform(patch("/api/cars/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"available\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false));
        mvc.perform(get("/api/cars/1"))
                .andExpect(jsonPath("$.available").value(false));
    }

    @Test
    void exposesHealthForKubernetes() throws Exception {
        mvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk());
    }
}
