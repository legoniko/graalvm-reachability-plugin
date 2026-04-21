package dev.oz.graalvm.reachability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetadataIndexSelectorTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void selectsExactTestedVersionFirst() throws Exception {
        ArrayNode entries = (ArrayNode) OBJECT_MAPPER.readTree("""
                [
                  {"metadata-version":"1.0.0","tested-versions":["2.0.0"]},
                  {"latest":true,"metadata-version":"1.1.0","tested-versions":["2.1.0"]}
                ]
                """);

        Optional<ObjectNode> selected = MetadataIndexSelector.select(entries, "2.0.0");
        assertTrue(selected.isPresent());
        assertEquals("1.0.0", selected.get().get("metadata-version").asText());
    }

    @Test
    void selectsDefaultRegexWhenNoExactMatch() throws Exception {
        ArrayNode entries = (ArrayNode) OBJECT_MAPPER.readTree("""
                [
                  {"metadata-version":"1.0.0","default-for":"2\\\\.0\\\\..*"},
                  {"latest":true,"metadata-version":"1.1.0"}
                ]
                """);

        Optional<ObjectNode> selected = MetadataIndexSelector.select(entries, "2.0.7");
        assertTrue(selected.isPresent());
        assertEquals("1.0.0", selected.get().get("metadata-version").asText());
    }

    @Test
    void fallsBackToLatestThenFirst() throws Exception {
        ArrayNode entriesWithLatest = (ArrayNode) OBJECT_MAPPER.readTree("""
                [
                  {"metadata-version":"1.0.0"},
                  {"latest":true,"metadata-version":"1.1.0"}
                ]
                """);

        Optional<ObjectNode> selectedLatest = MetadataIndexSelector.select(entriesWithLatest, "9.9.9");
        assertTrue(selectedLatest.isPresent());
        assertEquals("1.1.0", selectedLatest.get().get("metadata-version").asText());

        ArrayNode entriesWithoutLatest = (ArrayNode) OBJECT_MAPPER.readTree("""
                [
                  {"metadata-version":"1.0.0"},
                  {"metadata-version":"1.1.0"}
                ]
                """);

        Optional<ObjectNode> selectedFirst = MetadataIndexSelector.select(entriesWithoutLatest, "9.9.9");
        assertTrue(selectedFirst.isPresent());
        assertEquals("1.0.0", selectedFirst.get().get("metadata-version").asText());
    }
}
