package com.kriyanshtech.bodycam.config;

import org.hibernate.cfg.AvailableSettings;
import org.hibernate.type.format.jackson.Jackson3JsonFormatMapper;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class JacksonConfigTest {

    @Test
    void hibernateJsonFormatMapperUsesJackson3AndRoundTripsJsonNode() {
        JacksonConfig config = new JacksonConfig();
        JsonMapper jsonMapper = config.objectMapper();

        Map<String, Object> hibernateProperties = new HashMap<>();
        config.hibernateJsonFormatMapperCustomizer(jsonMapper).customize(hibernateProperties);

        Object configuredMapper = hibernateProperties.get(AvailableSettings.JSON_FORMAT_MAPPER);
        assertThat(configuredMapper).isInstanceOf(Jackson3JsonFormatMapper.class);

        Jackson3JsonFormatMapper formatMapper = (Jackson3JsonFormatMapper) configuredMapper;
        JsonNode original = jsonMapper.readTree("""
                {
                  "captureMode": "low_light_boost",
                  "lowLightStrategy": "camera2_low_light_boost",
                  "lightingScenario": "night",
                  "deviceBaseline": {
                    "manufacturer": "TestOEM",
                    "model": "BodyCam-X1",
                    "hardwareLevel": "FULL"
                  }
                }
                """);

        String serialized = formatMapper.toString(original, JsonNode.class);
        JsonNode deserialized = formatMapper.fromString(serialized, JsonNode.class);

        assertThat(deserialized).isEqualTo(original);
        assertThat(deserialized.path("captureMode").asString()).isEqualTo("low_light_boost");
        assertThat(deserialized.path("deviceBaseline").path("model").asString()).isEqualTo("BodyCam-X1");
    }
}
