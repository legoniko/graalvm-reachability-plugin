package dev.oz.graalvm.reachability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

final class MetadataIndexSelector {

    private MetadataIndexSelector() {
    }

    static Optional<ObjectNode> select(ArrayNode entries, String dependencyVersion) {
        List<ObjectNode> candidates = objectEntries(entries);
        if (candidates.isEmpty()) {
            return Optional.empty();
        }

        Optional<ObjectNode> exact = candidates.stream()
                .filter(entry -> testedVersions(entry).contains(dependencyVersion))
                .findFirst();
        if (exact.isPresent()) {
            return exact;
        }

        Optional<ObjectNode> regexMatch = candidates.stream()
                .filter(entry -> matchesDefaultFor(entry, dependencyVersion))
                .findFirst();
        if (regexMatch.isPresent()) {
            return regexMatch;
        }

        Optional<ObjectNode> latest = candidates.stream()
                .filter(entry -> entry.path("latest").asBoolean(false))
                .findFirst();
        if (latest.isPresent()) {
            return latest;
        }

        return Optional.of(candidates.get(0));
    }

    static List<String> requires(ObjectNode selectedEntry) {
        JsonNode requiresNode = selectedEntry.get("requires");
        if (requiresNode == null || !requiresNode.isArray()) {
            return Collections.emptyList();
        }
        List<String> requires = new ArrayList<>();
        for (JsonNode node : requiresNode) {
            if (node.isTextual()) {
                requires.add(node.asText());
            }
        }
        return requires;
    }

    private static List<ObjectNode> objectEntries(ArrayNode entries) {
        List<ObjectNode> result = new ArrayList<>();
        for (JsonNode node : entries) {
            if (node instanceof ObjectNode objectNode) {
                result.add(objectNode);
            }
        }
        return result;
    }

    private static List<String> testedVersions(ObjectNode entry) {
        JsonNode testedNode = entry.get("tested-versions");
        if (testedNode == null || !testedNode.isArray()) {
            return Collections.emptyList();
        }

        List<String> tested = new ArrayList<>();
        for (JsonNode node : testedNode) {
            if (node.isTextual()) {
                tested.add(node.asText());
            }
        }
        return tested;
    }

    private static boolean matchesDefaultFor(ObjectNode entry, String dependencyVersion) {
        JsonNode defaultFor = entry.get("default-for");
        if (defaultFor == null || !defaultFor.isTextual()) {
            return false;
        }

        try {
            return Pattern.compile(defaultFor.asText())
                    .matcher(dependencyVersion)
                    .matches();
        } catch (PatternSyntaxException ignored) {
            return false;
        }
    }
}
