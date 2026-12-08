package com.catrescue.api.service;

import com.catrescue.api.domain.TnrLocation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RescueDirectoryServiceTest {

    /** Fixed OSM answer, no network (Mockito cannot mock classes on this JDK). */
    private static OsmShelterLookupService osmReturning(TnrLocation... shelters) {
        return new OsmShelterLookupService(true, "http://localhost:9", 30) {
            @Override
            public List<TnrLocation> sheltersNear(double lat, double lng) {
                return List.of(shelters);
            }
        };
    }

    private static TnrLocation shelter(String id, String name, double lat, double lng) {
        return new TnrLocation(id, name, "", "", "", "", lat, lng, null);
    }

    @Test
    void farAwaySightingsGetLocalSheltersNotSanJose() {
        OsmShelterLookupService osm = osmReturning(shelter("osm-node-1", "Boston Animal Care", 42.33, -71.10));
        List<TnrLocation> near = new RescueDirectoryService(osm).nearest(42.34, -71.09, 5);
        assertThat(near).extracting(TnrLocation::name).containsExactly("Boston Animal Care");
    }

    @Test
    void osmCopyOfACuratedShelterIsDroppedAndListIsSortedByDistance() {
        OsmShelterLookupService osm = osmReturning(
                shelter("osm-way-2", "HSSV (OSM)", 37.4219, -121.8878),
                shelter("osm-node-3", "Nearby Shelter", 37.3600, -121.9000));
        List<TnrLocation> near = new RescueDirectoryService(osm).nearest(37.3382, -121.8863, 5);
        assertThat(near).extracting(TnrLocation::id).containsExactly("osm-node-3", "sj-acs", "sjacc", "hssv");
    }

    @Test
    void parsesNominatimResults() throws Exception {
        var place = new ObjectMapper().readTree("""
                {"osm_type":"way","osm_id":42,"lat":"42.3","lon":"-71.1","type":"animal_shelter",
                 "name":"City Shelter",
                 "address":{"house_number":"26","road":"Mahler Rd","city":"Boston","ISO3166-2-lvl4":"US-MA",
                            "postcode":"02131"},
                 "extratags":{"phone":"+1-617-635-5348"}}
                """);
        TnrLocation loc = OsmShelterLookupService.toLocation(place).orElseThrow();
        assertThat(loc.id()).isEqualTo("osm-way-42");
        assertThat(loc.streetAddress()).isEqualTo("26 Mahler Rd, Boston, MA 02131");
        assertThat(loc.phone()).isEqualTo("+1-617-635-5348");
        assertThat(loc.latitude()).isEqualTo(42.3);
        var vet = new ObjectMapper().readTree("{\"name\":\"Vet\",\"type\":\"veterinary\",\"lat\":\"1\",\"lon\":\"2\"}");
        assertThat(OsmShelterLookupService.toLocation(vet)).isEmpty();
    }
}
