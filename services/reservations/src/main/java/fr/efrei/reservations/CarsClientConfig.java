package fr.efrei.reservations;

import java.net.http.HttpClient;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class CarsClientConfig {

    /**
     * Client HTTP vers le service cars, avec des délais courts : si cars ne répond
     * pas, mieux vaut une erreur 503 rapide qu'une requête bloquée.
     */
    @Bean
    RestClient carsRestClient(RestClient.Builder builder, CarsProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                // HTTP/1.1 explicite : pas de tentative de passage en HTTP/2 en clair,
                // que le proxy Istio n'a pas besoin de gérer
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        return builder
                .baseUrl(properties.url().toString())
                .requestFactory(requestFactory)
                .build();
    }
}
