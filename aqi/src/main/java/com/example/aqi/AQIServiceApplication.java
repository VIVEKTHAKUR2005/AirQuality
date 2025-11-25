package com.example.aqi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@SpringBootApplication
public class AQIServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AQIServiceApplication.class, args);
    }

    @Bean
    public RestTemplate restTemplate() {
        return new RestTemplate();
    }

    // --- CORS Configuration (Allow Frontend Access) ---
    @Bean
    public CorsFilter corsFilter() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowCredentials(true);
        config.addAllowedOriginPattern("*"); // Allow all origins for this demo
        config.addAllowedHeader("*");
        config.addAllowedMethod("*");
        source.registerCorsConfiguration("/**", config);
        return new CorsFilter(source);
    }
}

// --- 1. Controller Layer ---
@RestController
@RequestMapping("/api/aqi")
class AQIController {

    private final AQIService aqiService;

    public AQIController(AQIService aqiService) {
        this.aqiService = aqiService;
    }

    @GetMapping
    public ResponseEntity<?> getCityAQI(@RequestParam String city) {
        if (city == null || city.trim().isEmpty()) {
            return ResponseEntity.badRequest().body("City name is required");
        }
        try {
            AQIData data = aqiService.getAQIForCity(city);
            return ResponseEntity.ok(data);
        } catch (RuntimeException e) {
            return ResponseEntity.status(500).body("Error fetching data: " + e.getMessage());
        }
    }
}

// --- 2. Service Layer (Business Logic & Caching) ---
@Service
class AQIService {

    // Using ConcurrentHashMap for thread-safe caching
    private final Map<String, CachedAQI> cache = new ConcurrentHashMap<>();
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    // API Token (In a real app, put this in application.properties)
    // NOTE: 'demo' token only works for specific cities like Shanghai. 
    // You must replace this with your own FREE key from https://aqicn.org/api/
    private final String API_TOKEN = "demo"; 
    private final String API_URL = "https://api.waqi.info/feed/{city}/?token={token}";
    
    // Cache Config
    private final long CACHE_TTL_SECONDS = 300; // 5 minutes
    private final int MAX_CACHE_SIZE = 100;

    public AQIService(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
        this.objectMapper = new ObjectMapper();
    }

    public AQIData getAQIForCity(String city) {
        String normalizedCity = city.toLowerCase().trim();

        // 1. Check Cache
        if (cache.containsKey(normalizedCity)) {
            CachedAQI cachedEntry = cache.get(normalizedCity);
            if (!isExpired(cachedEntry)) {
                System.out.println("Returning cached result for: " + normalizedCity);
                return cachedEntry.data;
            } else {
                cache.remove(normalizedCity); // Remove expired
            }
        }

        // 2. Fetch from External API
        System.out.println("Fetching from AQICN for: " + normalizedCity);
        AQIData data = fetchFromVendor(normalizedCity);

        // 3. Update Cache
        if (data != null) {
            enforceCacheLimit();
            cache.put(normalizedCity, new CachedAQI(data, Instant.now()));
        }

        return data;
    }

    private boolean isExpired(CachedAQI entry) {
        return Instant.now().minusSeconds(CACHE_TTL_SECONDS).isAfter(entry.timestamp);
    }

    private void enforceCacheLimit() {
        if (cache.size() >= MAX_CACHE_SIZE) {
            // Simple eviction: clear standard map. 
            // Production grade: Use Guava or Caffeine cache for LRU eviction.
            cache.clear(); 
        }
    }

    private AQIData fetchFromVendor(String city) {
        try {
            String url = API_URL.replace("{city}", city).replace("{token}", API_TOKEN);
            String response = restTemplate.getForObject(url, String.class);
            
            JsonNode root = objectMapper.readTree(response);
            
            if (!root.path("status").asText().equals("ok")) {
                throw new RuntimeException("Vendor returned status: " + root.path("status").asText());
            }

            JsonNode dataNode = root.path("data");
            
            // Map JSON to Domain Object
            AQIData aqiData = new AQIData();
            aqiData.setAqi(dataNode.path("aqi").asInt());
            aqiData.setCityName(dataNode.path("city").path("name").asText());
            aqiData.setDominantPollutant(dataNode.path("dominentpol").asText());
            aqiData.setTime(dataNode.path("time").path("s").asText());
            
            // Extract temperature if available (example attribute)
            if (dataNode.has("iaqi") && dataNode.path("iaqi").has("t")) {
                aqiData.setTemperature(dataNode.path("iaqi").path("t").path("v").asDouble());
            }
            
            return aqiData;

        } catch (Exception e) {
            throw new RuntimeException("Failed to parse external API response", e);
        }
    }

    // Inner class for Cache Wrapper
    private static class CachedAQI {
        AQIData data;
        Instant timestamp;

        public CachedAQI(AQIData data, Instant timestamp) {
            this.data = data;
            this.timestamp = timestamp;
        }
    }
}

// --- 3. DTO / Model ---
class AQIData {
    private String cityName;
    private int aqi;
    private String dominantPollutant;
    private double temperature;
    private String time;

    // Getters and Setters
    public String getCityName() { return cityName; }
    public void setCityName(String cityName) { this.cityName = cityName; }
    public int getAqi() { return aqi; }
    public void setAqi(int aqi) { this.aqi = aqi; }
    public String getDominantPollutant() { return dominantPollutant; }
    public void setDominantPollutant(String dominantPollutant) { this.dominantPollutant = dominantPollutant; }
    public double getTemperature() { return temperature; }
    public void setTemperature(double temperature) { this.temperature = temperature; }
    public String getTime() { return time; }
    public void setTime(String time) { this.time = time; }
}