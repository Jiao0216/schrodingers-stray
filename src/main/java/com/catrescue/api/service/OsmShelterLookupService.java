package com.catrescue.api.service;

import com.catrescue.api.domain.TnrLocation;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriBuilder;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Animal shelters near a point, from OpenStreetMap via Nominatim ({@code amenity=animal_shelter}).
 * <p>
 * Lets the rescue list follow wherever the photo was taken instead of always showing the South Bay placeholders.
 * Nominatim (the geocoder the frontend already uses) is preferred over Overpass, whose public servers are often at
 * capacity. Its usage policy asks for a real User-Agent and light load, so results are cached per ~5 km cell for a
 * day, and every failure returns an empty list so the caller falls back to its static entries.
 */
@Service
public class OsmShelterLookupService {

    private static final Logger log = LoggerFactory.getLogger(OsmShelterLookupService.class);
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final Pattern OSM_ID = Pattern.compile("osm-(node|way|relation)-(\\d+)");

    private final WebClient webClient;
    private final boolean enabled;
    private final double radiusKm;
    private final Map<String, CachedResult> byCell = new ConcurrentHashMap<>();
    private final Map<String, TnrLocation> byId = new ConcurrentHashMap<>();

    private record CachedResult(List<TnrLocation> shelters, Instant fetchedAt) {
    }

    public OsmShelterLookupService(
            @Value("${cat-rescue.directory.osm.enabled:true}") boolean enabled,
            @Value("${cat-rescue.directory.osm.nominatim-url:https://nominatim.openstreetmap.org}") String url,
            @Value("${cat-rescue.directory.osm.radius-km:30}") int radiusKm) {
        this.webClient = WebClient.builder().baseUrl(url)
                .defaultHeader("User-Agent", "schrodingers-stray/1.0 (cat rescue app)").build();
        this.enabled = enabled;
        this.radiusKm = radiusKm;
    }

    public List<TnrLocation> sheltersNear(double lat, double lng) {
        if (!enabled) {
            return List.of();
        }
        String cell = String.format(Locale.ROOT, "%.2f,%.2f", Math.round(lat * 20) / 20.0, Math.round(lng * 20) / 20.0);
        CachedResult cached = byCell.get(cell);
        if (cached != null && cached.fetchedAt().plus(CACHE_TTL).isAfter(Instant.now())) {
            return cached.shelters();
        }
        double dLat = radiusKm / 111.0;
        double dLng = radiusKm / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(lat))));
        String viewbox = String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", lng - dLng, lat + dLat, lng + dLng, lat - dLat);
        Optional<List<TnrLocation>> fetched = fetch(uri -> uri.path("/search")
                .queryParam("q", "animal shelter")
                .queryParam("format", "jsonv2")
                .queryParam("viewbox", viewbox)
                .queryParam("bounded", 1)
                .queryParam("limit", 20)
                .queryParam("addressdetails", 1)
                .queryParam("extratags", 1)
                .build());
        fetched.ifPresent(list -> byCell.put(cell, new CachedResult(list, Instant.now())));
        return fetched.orElse(List.of());
    }

    /** A shelter returned earlier (or looked up again by its OSM id, e.g. after a restart). */
    public Optional<TnrLocation> findById(String id) {
        if (id == null || !enabled) {
            return Optional.empty();
        }
        TnrLocation known = byId.get(id);
        if (known != null) {
            return Optional.of(known);
        }
        Matcher m = OSM_ID.matcher(id);
        if (!m.matches()) {
            return Optional.empty();
        }
        String osmId = Character.toUpperCase(m.group(1).charAt(0)) + m.group(2);
        return fetch(uri -> uri.path("/lookup")
                .queryParam("osm_ids", osmId)
                .queryParam("format", "jsonv2")
                .queryParam("addressdetails", 1)
                .queryParam("extratags", 1)
                .build())
                .flatMap(list -> list.stream().findFirst());
    }

    private Optional<List<TnrLocation>> fetch(Function<UriBuilder, URI> uri) {
        try {
            JsonNode body = webClient.get().uri(uri).retrieve().bodyToMono(JsonNode.class).block(TIMEOUT);
            List<TnrLocation> out = new ArrayList<>();
            if (body != null) {
                for (JsonNode place : body) {
                    toLocation(place).ifPresent(loc -> {
                        out.add(loc);
                        byId.put(loc.id(), loc);
                    });
                }
            }
            return Optional.of(out);
        } catch (RuntimeException e) {
            log.warn("OpenStreetMap shelter lookup failed: {}", e.toString());
            return Optional.empty();
        }
    }

    /** One Nominatim result; unnamed places and anything that is not an animal shelter are skipped. */
    static Optional<TnrLocation> toLocation(JsonNode place) {
        String name = place.path("name").asText("").trim();
        if (name.isEmpty() || !"animal_shelter".equals(place.path("type").asText())) {
            return Optional.empty();
        }
        JsonNode a = place.path("address");
        JsonNode extra = place.path("extratags");
        String city = Stream.of("city", "town", "village", "suburb")
                .map(k -> a.path(k).asText(""))
                .filter(s -> !s.isBlank())
                .findFirst().orElse("");
        String street = Stream.of(
                        (a.path("house_number").asText("") + " " + a.path("road").asText("")).trim(),
                        city,
                        (a.path("ISO3166-2-lvl4").asText("").replaceFirst("^US-", "") + " " + a.path("postcode").asText("")).trim())
                .filter(s -> !s.isBlank())
                .collect(Collectors.joining(", "));
        String phone = extra.path("phone").asText(extra.path("contact:phone").asText(""));
        String website = extra.path("website").asText(extra.path("contact:website").asText(""));
        return Optional.of(new TnrLocation(
                "osm-" + place.path("osm_type").asText() + "-" + place.path("osm_id").asText(),
                name,
                "Animal shelter listed on OpenStreetMap; call ahead to confirm intake and hours",
                city,
                street,
                phone,
                place.path("lat").asDouble(),
                place.path("lon").asDouble(),
                website.isBlank() ? null : website));
    }
}
