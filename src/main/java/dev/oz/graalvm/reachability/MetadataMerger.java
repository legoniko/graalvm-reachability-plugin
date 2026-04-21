package dev.oz.graalvm.reachability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class MetadataMerger {

    private MetadataMerger() {
    }

    static ObjectNode merge(List<ObjectNode> metadataDocuments, ObjectMapper objectMapper) {
        Map<String, LinkedHashMap<String, JsonNode>> bySection = new LinkedHashMap<>();

        for (ObjectNode document : metadataDocuments) {
            document.fields().forEachRemaining(field -> {
                if (!field.getValue().isArray()) {
                    return;
                }

                LinkedHashMap<String, JsonNode> sectionEntries = bySection.computeIfAbsent(
                        field.getKey(),
                        ignored -> new LinkedHashMap<>()
                );

                ArrayNode arrayNode = (ArrayNode) field.getValue();
                for (JsonNode entryNode : arrayNode) {
                    String key = canonicalKey(entryNode, objectMapper);
                    sectionEntries.putIfAbsent(key, entryNode.deepCopy());
                }
            });
        }

        ObjectNode merged = objectMapper.createObjectNode();
        bySection.forEach((section, entries) -> {
            ArrayNode target = merged.putArray(section);
            entries.values().forEach(target::add);
        });
        return merged;
    }

    private static String canonicalKey(JsonNode node, ObjectMapper objectMapper) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ignored) {
            return node.toString();
        }
    }
}
