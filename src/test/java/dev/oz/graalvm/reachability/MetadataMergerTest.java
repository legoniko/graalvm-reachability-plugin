package dev.oz.graalvm.reachability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetadataMergerTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void mergesSectionsAndDeduplicatesEntries() throws Exception {
        ObjectNode first = (ObjectNode) OBJECT_MAPPER.readTree("""
                {
                  "reflection": [
                    {"type":"a.A","allDeclaredConstructors":true}
                  ],
                  "resources": [
                    {"glob":"config/*.yml"}
                  ]
                }
                """);
        ObjectNode second = (ObjectNode) OBJECT_MAPPER.readTree("""
                {
                  "reflection": [
                    {"type":"a.A","allDeclaredConstructors":true},
                    {"type":"b.B","allDeclaredMethods":true}
                  ]
                }
                """);

        ObjectNode merged = MetadataMerger.merge(List.of(first, second), OBJECT_MAPPER);

        assertTrue(merged.has("reflection"));
        assertTrue(merged.has("resources"));
        assertEquals(2, merged.get("reflection").size());
        assertEquals(1, merged.get("resources").size());
    }
}
