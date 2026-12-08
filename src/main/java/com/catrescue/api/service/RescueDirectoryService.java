package com.catrescue.api.service;

import com.catrescue.api.domain.TnrLocation;
import com.catrescue.api.dto.TnrLocationDto;
import com.catrescue.api.util.GeoUtils;
import com.catrescue.api.util.TnrLocationMapper;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Rescue / care options near a point: the curated South Bay entries below plus animal shelters from OpenStreetMap,
 * so the list follows the photo's location. Curated entries farther than {@link #CURATED_MAX_KM} are left out, so
 * a sighting in another city does not get San Jose shelters.
 */
@Service
public class RescueDirectoryService {

    static final double CURATED_MAX_KM = 80;
    /** An OSM shelter this close to a curated entry is the same place: keep the curated copy. */
    private static final double SAME_PLACE_KM = 0.5;

    private final OsmShelterLookupService osmShelters;

    public RescueDirectoryService(OsmShelterLookupService osmShelters) {
        this.osmShelters = osmShelters;
    }

    private static final List<TnrLocation> ENTRIES = List.of(
            new TnrLocation(
                    "sj-acs",
                    "San Jose Animal Care Services",
                    "Municipal intake and rescue coordination for injured or at-risk animals",
                    "San Jose",
                    "2750 Monterey Rd, San Jose, CA 95111",
                    "+1-408-794-7297",
                    37.2944,
                    -121.8504,
                    "https://www.sanjoseca.gov/your-government/departments/animal-care-services"
            ),
            new TnrLocation(
                    "hssv",
                    "Humane Society of Silicon Valley",
                    "Rescue support, adoption, and community cat guidance in South Bay",
                    "Milpitas",
                    "901 Ames Ave, Milpitas, CA 95035",
                    "+1-408-262-2133",
                    37.4217,
                    -121.8876,
                    "https://www.hssv.org/"
            ),
            new TnrLocation(
                    "sjacc",
                    "Santa Clara County Animal Services (area resources)",
                    "County-level contact points and partner rescues; verify jurisdiction before dispatch",
                    "Santa Clara County",
                    "Service area varies by city and shelter partner",
                    "",
                    37.3541,
                    -121.9552,
                    null
            )
    );

    public List<TnrLocation> nearest(double lat, double lng, int limit) {
        List<TnrLocation> curated = ENTRIES.stream()
                .filter(e -> GeoUtils.haversineKm(lat, lng, e.latitude(), e.longitude()) <= CURATED_MAX_KM)
                .toList();
        List<TnrLocation> osm = osmShelters.sheltersNear(lat, lng).stream()
                .filter(o -> curated.stream().noneMatch(c ->
                        GeoUtils.haversineKm(c.latitude(), c.longitude(), o.latitude(), o.longitude()) < SAME_PLACE_KM))
                .toList();
        return Stream.concat(curated.stream(), osm.stream())
                .sorted(Comparator.comparingDouble(e -> GeoUtils.haversineKm(lat, lng, e.latitude(), e.longitude())))
                .limit(limit)
                .toList();
    }

    public Optional<TnrLocation> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return ENTRIES.stream().filter(e -> e.id().equals(id)).findFirst().or(() -> osmShelters.findById(id));
    }

    public List<TnrLocationDto> nearestDtos(double lat, double lng, int limit) {
        return nearest(lat, lng, limit).stream()
                .map(e -> TnrLocationMapper.toDto(e, lat, lng))
                .toList();
    }

    public Optional<TnrLocationDto> findDtoById(String id, double lat, double lng) {
        return findById(id).map(e -> TnrLocationMapper.toDto(e, lat, lng));
    }
}
