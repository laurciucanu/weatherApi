package com.weatherapp.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GoogleWeatherService {
    private final WebClient webClient;
    private final String apiKey;

    public GoogleWeatherService(WebClient.Builder webClientBuilder,
                                @Value("${googleweather.api.key}") String apiKey,
                                @Value("${googleweather.base.url}") String baseUrl) {
        this.webClient = webClientBuilder.baseUrl(baseUrl).build();
        this.apiKey = apiKey;
    }

    public JsonNode getCurrentConditions(double latitude, double longitude) {
        return getWeather("/v1/currentConditions:lookup", latitude, longitude, null);
    }

    public JsonNode getDailyForecast(double latitude, double longitude, int days) {
        return getWeather("/v1/forecast/days:lookup", latitude, longitude, days);
    }

    private JsonNode getWeather(String path, double latitude, double longitude, Integer days) {
        if (apiKey.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "Google Weather API key is not configured."
            );
        }

        return webClient.get()
            .uri(uriBuilder -> {
                var uri = uriBuilder
                    .path(path)
                    .queryParam("key", apiKey)
                    .queryParam("location.latitude", latitude)
                    .queryParam("location.longitude", longitude);
                if (days != null) {
                    uri.queryParam("days", days);
                }
                return uri.build();
            })
            .retrieve()
            .bodyToMono(JsonNode.class)
            .block();
    }
}
