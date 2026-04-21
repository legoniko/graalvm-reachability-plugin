package dev.oz.graalvm.reachability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

public abstract class GenerateReachabilityMetadataTask extends DefaultTask {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Input
    public abstract Property<String> getRepositoryBaseUrl();

    @Input
    public abstract Property<String> getConfigurationName();

    @org.gradle.api.tasks.Optional
    @InputDirectory
    public abstract DirectoryProperty getLocalMetadataDirectory();

    @Internal
    public abstract DirectoryProperty getCacheDirectory();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @Input
    public abstract Property<Boolean> getFailOnMissingMetadata();

    @org.gradle.api.tasks.Optional
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getApplicationClassDirectories();

    @TaskAction
    public void generate() {
        Set<DependencyCoordinate> resolvedDependencies = resolveRuntimeDependencies();
        Map<String, String> versionByGa = resolvedDependencies.stream()
                .collect(Collectors.toMap(DependencyCoordinate::ga, DependencyCoordinate::version, (left, right) -> left, LinkedHashMap::new));

        List<ObjectNode> metadataDocuments = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        ArrayDeque<DependencyCoordinate> queue = new ArrayDeque<>(resolvedDependencies);
        Set<String> visited = new LinkedHashSet<>();

        while (!queue.isEmpty()) {
            DependencyCoordinate coordinate = queue.removeFirst();
            if (!visited.add(coordinate.gav())) {
                continue;
            }

            Optional<ResolvedMetadata> metadata = resolveMetadata(coordinate);
            if (metadata.isEmpty()) {
                missing.add(coordinate.gav());
                continue;
            }

            metadataDocuments.add(metadata.get().metadataDocument());
            for (String requiredGa : metadata.get().requiredCoordinates()) {
                String[] parts = requiredGa.split(":");
                if (parts.length != 2) {
                    continue;
                }
                String version = versionByGa.get(requiredGa);
                if (version == null) {
                    continue;
                }
                queue.addLast(new DependencyCoordinate(parts[0], parts[1], version));
            }
        }
        ObjectNode applicationMetadata = ApplicationClassReachabilityAnalyzer.analyze(
                getApplicationClassDirectories().getFiles(),
                OBJECT_MAPPER
        );
        int applicationReflectionCount = applicationMetadata.path("reflection").size();
        if (!applicationMetadata.isEmpty()) {
            metadataDocuments.add(applicationMetadata);
        }

        ObjectNode merged = MetadataMerger.merge(metadataDocuments, OBJECT_MAPPER);
        Path outputFile = outputFilePath();
        try {
            Files.createDirectories(outputFile.getParent());
            OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValue(outputFile.toFile(), merged);
        } catch (IOException e) {
            throw new GradleException("Failed to write merged reachability metadata file", e);
        }

        getLogger().lifecycle(
                "Generated reachability metadata at {} (resolved={}, missing={}, applicationReflection={})",
                outputFile,
                metadataDocuments.size(),
                missing.size(),
                applicationReflectionCount
        );

        if (getFailOnMissingMetadata().getOrElse(false) && !missing.isEmpty()) {
            throw new GradleException("Missing curated metadata for dependencies: " + String.join(", ", missing));
        }
    }

    private Set<DependencyCoordinate> resolveRuntimeDependencies() {
        String configurationName = getConfigurationName().getOrElse("runtimeClasspath");
        Configuration configuration = getProject().getConfigurations().findByName(configurationName);
        if (configuration == null) {
            throw new GradleException("Configuration '" + configurationName + "' not found.");
        }

        Set<DependencyCoordinate> dependencies = new LinkedHashSet<>();
        for (ResolvedArtifactResult artifact : configuration.getIncoming().getArtifacts().getArtifacts()) {
            ComponentIdentifier identifier = artifact.getId().getComponentIdentifier();
            if (identifier instanceof ModuleComponentIdentifier moduleId) {
                dependencies.add(new DependencyCoordinate(moduleId.getGroup(), moduleId.getModule(), moduleId.getVersion()));
            }
        }
        return dependencies;
    }

    private Optional<ResolvedMetadata> resolveMetadata(DependencyCoordinate dependency) {
        String basePath = dependency.repositoryPath();
        Optional<String> indexText = readText(basePath + "/index.json");
        if (indexText.isEmpty()) {
            return Optional.empty();
        }

        try {
            JsonNode indexJson = OBJECT_MAPPER.readTree(indexText.get());
            if (!(indexJson instanceof ArrayNode indexEntries)) {
                return Optional.empty();
            }

            Optional<ObjectNode> selectedEntry = MetadataIndexSelector.select(indexEntries, dependency.version());
            if (selectedEntry.isEmpty()) {
                return Optional.empty();
            }

            String metadataVersion = selectedEntry.get().path("metadata-version").asText(null);
            if (metadataVersion == null || metadataVersion.isBlank()) {
                return Optional.empty();
            }

            Optional<String> metadataText = readText(basePath + "/" + metadataVersion + "/reachability-metadata.json");
            if (metadataText.isEmpty()) {
                return Optional.empty();
            }

            JsonNode metadataJson = OBJECT_MAPPER.readTree(metadataText.get());
            if (!(metadataJson instanceof ObjectNode metadataObject)) {
                return Optional.empty();
            }
            return Optional.of(new ResolvedMetadata(metadataObject, MetadataIndexSelector.requires(selectedEntry.get())));
        } catch (IOException e) {
            getLogger().warn("Failed to parse metadata for {}", dependency.gav(), e);
            return Optional.empty();
        }
    }

    private Optional<String> readText(String relativePath) {
        Optional<String> local = readFromLocalSnapshot(relativePath);
        if (local.isPresent()) {
            return local;
        }

        Path cachePath = cachePath(relativePath);
        if (Files.exists(cachePath)) {
            return readFile(cachePath);
        }

        return fetchAndCache(relativePath, cachePath);
    }

    private Optional<String> readFromLocalSnapshot(String relativePath) {
        if (!getLocalMetadataDirectory().isPresent()) {
            return Optional.empty();
        }

        Path configuredPath = getLocalMetadataDirectory().getAsFile().get().toPath();
        Path direct = configuredPath.resolve(relativePath);
        if (Files.exists(direct)) {
            return readFile(direct);
        }

        Path nestedMetadata = configuredPath.resolve("metadata").resolve(relativePath);
        if (Files.exists(nestedMetadata)) {
            return readFile(nestedMetadata);
        }
        return Optional.empty();
    }

    private Path cachePath(String relativePath) {
        return getCacheDirectory().getAsFile().get().toPath().resolve(relativePath);
    }

    private Optional<String> fetchAndCache(String relativePath, Path cachePath) {
        String baseUrl = trimTrailingSlash(getRepositoryBaseUrl().getOrElse(
                "https://raw.githubusercontent.com/oracle/graalvm-reachability-metadata/master/metadata"
        ));
        String urlString = baseUrl + "/" + relativePath;

        try {
            HttpURLConnection connection = (HttpURLConnection) new URL(urlString).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(7000);
            connection.setRequestProperty("Accept", "application/json");

            int responseCode = connection.getResponseCode();
            if (responseCode != 200) {
                return Optional.empty();
            }

            try (InputStream in = connection.getInputStream()) {
                String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                Files.createDirectories(cachePath.getParent());
                Files.writeString(cachePath, body, StandardCharsets.UTF_8);
                return Optional.of(body);
            }
        } catch (IOException e) {
            getLogger().info("Unable to fetch metadata from {}", urlString);
            return Optional.empty();
        }
    }

    private Optional<String> readFile(Path path) {
        try {
            return Optional.of(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            getLogger().info("Unable to read metadata file {}", path);
            return Optional.empty();
        }
    }

    private String trimTrailingSlash(String value) {
        if (value.endsWith("/")) {
            return value.substring(0, value.length() - 1);
        }
        return value;
    }

    private Path outputFilePath() {
        String group = getProject().getGroup() != null && !"unspecified".equals(getProject().getGroup().toString())
                ? getProject().getGroup().toString()
                : "application";
        String safeGroup = group.replaceAll("\\s+", "-");
        String safeName = getProject().getName().replaceAll("\\s+", "-");

        return getOutputDirectory().getAsFile().get().toPath()
                .resolve("META-INF")
                .resolve("native-image")
                .resolve(safeGroup)
                .resolve(safeName)
                .resolve("reachability-metadata.json");
    }

    private record ResolvedMetadata(ObjectNode metadataDocument, List<String> requiredCoordinates) {
    }
}
