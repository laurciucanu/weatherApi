package com.weatherapp.controller;

import com.weatherapp.dto.openmeteo.OpenMeteoResponse;
import com.weatherapp.dto.owm.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.weatherapp.service.GoogleWeatherService;
import com.weatherapp.service.OpenMeteoService;
import com.weatherapp.service.OpenWeatherMapService;
import com.weatherapp.util.DistanceCalculator;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Controller
public class WeatherController {
    private final OpenWeatherMapService owmService;
    private final OpenMeteoService meteoService;
    private final GoogleWeatherService googleWeatherService;

    public WeatherController(OpenWeatherMapService owmService, OpenMeteoService meteoService,
                             GoogleWeatherService googleWeatherService) {
        this.owmService = owmService;
        this.meteoService = meteoService;
        this.googleWeatherService = googleWeatherService;
    }

    @GetMapping("/")
    public String index() {
        return "index";
    }

    @PostMapping("/weather")
    public String getWeather(@RequestParam String city, Model model) {
        try {
            OwmWeatherResponse weather = owmService.getCurrentWeather(city);
            List<OwmForecastResponse.ForecastItem> forecast = owmService.getForecast(city);

            model.addAttribute("weather", weather);
            model.addAttribute("forecast", forecast);
            model.addAttribute("city_name", weather.name());
            model.addAttribute("outlook", "Long-term outlook for " + city + ": Typical seasonal patterns suggest stable temperatures, but precise daily forecasts are unavailable beyond 5 days on the free tier.");

            return "index";
        } catch (Exception e) {
            model.addAttribute("error", "Unable to connect to the weather service or city not found.");
            return "index";
        }
    }

    @GetMapping("/v2")
    public String getWeatherV2(@RequestParam(required = false) String city,
                              @RequestParam(defaultValue = "5") int days,
                              Model model) {
        return processV2(city, days, model);
    }

    @GetMapping("/v3")
    public String getWeatherV3(@RequestParam(required = false) String city,
                               @RequestParam(defaultValue = "5") int days,
                               Model model) {
        return processV3(city, days, model);
    }

    @PostMapping("/v3")
    public String postWeatherV3(@RequestParam String city,
                                @RequestParam(defaultValue = "5") int days,
                                Model model) {
        return processV3(city, days, model);
    }

    @PostMapping("/v2")
    public String postWeatherV2(@RequestParam String city,
                                @RequestParam(defaultValue = "5") int days,
                                Model model) {
        return processV2(city, days, model);
    }

    private String processV2(String city, int days, Model model) {
        if (city == null || city.isEmpty()) {
            return "index_v2";
        }

        int cappedDays = Math.min(days, 16);

        try {
            OwmGeoResponse coords = owmService.getCoords(city);
            if (coords == null) {
                model.addAttribute("error", "City not found. Please check the spelling.");
                return "index_v2";
            }

            OpenMeteoResponse meteoData = meteoService.getWeatherAndForecast(coords.lat(), coords.lon(), cappedDays);

            // Prepare forecast list to match the Python structure
            List<Map<String, Object>> forecastList = new ArrayList<>();
            OpenMeteoResponse.Daily daily = meteoData.daily();
            for (int i = 0; i < daily.time().size(); i++) {
                Map<String, Object> item = new HashMap<>();
                item.put("date", daily.time().get(i));
                item.put("max", daily.temperature_2m_max().get(i));
                item.put("min", daily.temperature_2m_min().get(i));
                item.put("precip", daily.precipitation_sum().get(i));
                item.put("code", daily.weather_code().get(i));
                forecastList.add(item);
            }

            double userLat = 44.4268, userLon = 26.1025;
            double distance = DistanceCalculator.calculateDistance(userLat, userLon, coords.lat(), coords.lon());

            Map<String, Object> historical = new HashMap<>();
            historical.put("record_high", Map.of("val", "39.6°C", "date", "July 19, 2007"));
            historical.put("record_low", Map.of("val", "-29.7°C", "date", "December 28, 1996"));
            historical.put("avg_temp", "12.4°C");

            model.addAttribute("weather", meteoData.current());
            model.addAttribute("forecast", forecastList);
            model.addAttribute("city_name", coords.name());
            model.addAttribute("distance", Math.round(distance * 10.0) / 10.0);
            model.addAttribute("google_maps_url", "https://www.google.com/maps/search/?api=1&query=" + coords.name());
            model.addAttribute("historical", historical);
            model.addAttribute("sunrise", daily.sunrise().get(0));
            model.addAttribute("sunset", daily.sunset().get(0));
            model.addAttribute("days", days);
            model.addAttribute("city", city);
            model.addAttribute("current_condition_code", meteoData.current().weather_code());
            model.addAttribute("current_max", daily.temperature_2m_max().get(0));
            model.addAttribute("current_min", daily.temperature_2m_min().get(0));

            return "index_v2";
        } catch (Exception e) {
            model.addAttribute("error", "Unable to connect to weather service.");
            return "index_v2";
        }
    }

    private String processV3(String city, int days, Model model) {
        model.addAttribute("v3", true);
        model.addAttribute("days", Math.min(Math.max(days, 1), 10));
        if (city == null || city.isBlank()) {
            return "index_v2";
        }

        int forecastDays = Math.min(Math.max(days, 1), 10);
        model.addAttribute("city", city);

        try {
            OwmGeoResponse coords = owmService.getCoords(city);
            if (coords == null) {
                model.addAttribute("error", "City not found. Please check the spelling.");
                return "index_v2";
            }

            JsonNode current = googleWeatherService.getCurrentConditions(coords.lat(), coords.lon());
            JsonNode forecastResponse = googleWeatherService.getDailyForecast(
                coords.lat(), coords.lon(), forecastDays
            );
            JsonNode forecastDaysNode = requiredNode(forecastResponse, "forecastDays");
            if (!forecastDaysNode.isArray() || forecastDaysNode.isEmpty()) {
                throw new IllegalStateException("Google Weather returned no daily forecasts.");
            }

            List<Map<String, Object>> forecastList = new ArrayList<>();
            for (JsonNode day : forecastDaysNode) {
                JsonNode displayDate = requiredNode(day, "displayDate");
                JsonNode daytime = requiredNode(day, "daytimeForecast");
                String date = LocalDate.of(
                    requiredInt(displayDate, "year"),
                    requiredInt(displayDate, "month"),
                    requiredInt(displayDate, "day")
                ).toString();

                Map<String, Object> item = new HashMap<>();
                item.put("date", date);
                item.put("max", requiredDouble(day, "maxTemperature", "degrees"));
                item.put("min", requiredDouble(day, "minTemperature", "degrees"));
                item.put("precip", requiredDouble(daytime, "precipitation", "qpf", "quantity"));
                item.put("condition", requiredText(daytime, "weatherCondition", "description", "text"));
                forecastList.add(item);
            }

            JsonNode today = forecastDaysNode.get(0);
            JsonNode sunEvents = requiredNode(today, "sunEvents");
            ZoneId timeZone = ZoneId.of(requiredText(current, "timeZone", "id"));
            Map<String, Object> weather = new HashMap<>();
            weather.put("temperature_2m", requiredDouble(current, "temperature", "degrees"));
            weather.put("apparent_temperature", requiredDouble(current, "feelsLikeTemperature", "degrees"));
            weather.put("relative_humidity_2m", requiredDouble(current, "relativeHumidity"));
            weather.put("wind_speed_10m", requiredDouble(current, "wind", "speed", "value"));

            double distance = DistanceCalculator.calculateDistance(
                44.4268, 26.1025, coords.lat(), coords.lon()
            );
            Map<String, Object> historical = Map.of(
                "record_high", Map.of("val", "N/A", "date", "Not provided by Google Weather"),
                "record_low", Map.of("val", "N/A", "date", "Not provided by Google Weather"),
                "avg_temp", "N/A"
            );

            model.addAttribute("weather", weather);
            model.addAttribute("forecast", forecastList);
            model.addAttribute("city_name", coords.name());
            model.addAttribute("distance", Math.round(distance * 10.0) / 10.0);
            model.addAttribute("google_maps_url",
                "https://www.google.com/maps/search/?api=1&query=" + coords.name());
            model.addAttribute("historical", historical);
            model.addAttribute("sunrise", formatTime(requiredText(sunEvents, "sunriseTime"), timeZone));
            model.addAttribute("sunset", formatTime(requiredText(sunEvents, "sunsetTime"), timeZone));
            model.addAttribute("current_condition_description",
                requiredText(current, "weatherCondition", "description", "text"));
            model.addAttribute("current_max", requiredDouble(today, "maxTemperature", "degrees"));
            model.addAttribute("current_min", requiredDouble(today, "minTemperature", "degrees"));
            return "index_v2";
        } catch (WebClientResponseException e) {
            model.addAttribute("error",
                "Unable to connect to a weather service (HTTP " + e.getStatusCode().value() + ").");
            return "index_v2";
        } catch (ResponseStatusException e) {
            model.addAttribute("error", e.getReason());
            return "index_v2";
        }
    }

    private static JsonNode requiredNode(JsonNode node, String... fields) {
        for (String field : fields) {
            node = node.path(field);
            if (node.isMissingNode() || node.isNull()) {
                throw new IllegalStateException("Google Weather response is missing " + field + ".");
            }
        }
        return node;
    }

    private static double requiredDouble(JsonNode node, String... fields) {
        JsonNode value = requiredNode(node, fields);
        if (!value.isNumber()) {
            throw new IllegalStateException("Google Weather response contains a non-numeric value.");
        }
        return value.doubleValue();
    }

    private static int requiredInt(JsonNode node, String field) {
        JsonNode value = requiredNode(node, field);
        if (!value.canConvertToInt()) {
            throw new IllegalStateException("Google Weather response contains an invalid date.");
        }
        return value.intValue();
    }

    private static String requiredText(JsonNode node, String... fields) {
        JsonNode value = requiredNode(node, fields);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalStateException("Google Weather response contains an invalid text value.");
        }
        return value.asText();
    }

    private static String formatTime(String timestamp, ZoneId timeZone) {
        return OffsetDateTime.parse(timestamp)
            .atZoneSameInstant(timeZone)
            .format(DateTimeFormatter.ofPattern("HH:mm"));
    }
}
