package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.serializers.JacksonMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class NetworkVolumeTest {
    @Test
    void mapsRunPodNetworkVolumeJson() throws Exception {
        NetworkVolume volume = JacksonMapper.ofJson().readValue("""
            {"id":"2q9m7x4c","name":"training-dataset","size":100,
             "dataCenter":"US-KS-2","type":"HIGH_PERFORMANCE",
             "futureField":"ignored"}
            """, NetworkVolume.class);

        assertEquals("2q9m7x4c", volume.getId());
        assertEquals("training-dataset", volume.getName());
        assertEquals(100, volume.getSize());
        assertEquals("US-KS-2", volume.getDataCenter());
        assertEquals("HIGH_PERFORMANCE", volume.getType());

        JsonNode serialized = JacksonMapper.ofJson().readTree(JacksonMapper.ofJson().writeValueAsString(volume));
        assertEquals("2q9m7x4c", serialized.get("id").asText());
        assertEquals("US-KS-2", serialized.get("dataCenter").asText());
        assertFalse(serialized.has("ID"));
    }

    @Test
    void mapsNetworkVolumePageAndCursor() throws Exception {
        NetworkVolumePage page = JacksonMapper.ofJson().readValue("""
            {"networkVolumes":[{"id":"2q9m7x4c","name":"training-dataset",
                                "size":100,"dataCenter":"US-KS-2","type":"HIGH_PERFORMANCE"}],
             "pagination":{"nextCursor":"next-page-token","hasNextPage":true}}
            """, NetworkVolumePage.class);

        assertNotNull(page.getNetworkVolumes());
        assertEquals(1, page.getNetworkVolumes().size());
        assertEquals("2q9m7x4c", page.getNetworkVolumes().getFirst().getId());
        assertNotNull(page.getPagination());
        assertEquals("next-page-token", page.getPagination().getNextCursor());
        assertEquals(true, page.getPagination().getHasNextPage());
    }
}
