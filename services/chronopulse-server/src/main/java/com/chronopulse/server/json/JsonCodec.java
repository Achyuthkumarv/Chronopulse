package com.chronopulse.server.json;

import com.chronopulse.api.StepSpec;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Converts between the raw JSON text stored in {@code jsonb} columns and Java values, using the
 * application's own Jackson 3 mapper so the database and the REST API agree on every format.
 */
@Component
public class JsonCodec {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final TypeReference<List<StepSpec>> STEPS = new TypeReference<>() {
    };

    private final JsonMapper mapper;

    public JsonCodec(JsonMapper mapper) {
        this.mapper = mapper;
    }

    public String write(Object value) {
        return mapper.writeValueAsString(value);
    }

    /** Parses a JSON object; {@code null} stays {@code null}. */
    public Map<String, Object> readMap(String json) {
        return json == null ? null : mapper.readValue(json, MAP);
    }

    public List<StepSpec> readSteps(String json) {
        return mapper.readValue(json, STEPS);
    }
}
