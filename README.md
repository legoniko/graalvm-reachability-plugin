# GraalVM Reachability Metadata Gradle Plugin (MVP)

This project provides a standalone Gradle plugin that generates a merged `reachability-metadata.json` from curated dependency metadata in the Oracle GraalVM reachability metadata repository.

## What the MVP does

- Resolves dependencies from a configurable classpath (default: `runtimeClasspath`)
- Looks up curated metadata for each dependency
- Uses local metadata snapshot first (if configured), then local cache, then remote fallback
- Selects the best metadata entry from `index.json` (exact tested version, then `default-for`, then `latest`)
- Merges metadata sections and removes duplicates
- Writes generated metadata into:

`build/generated/resources/graalvm-reachability/META-INF/native-image/<project-group-or-application>/<project-name>/reachability-metadata.json`

The plugin wires generation into `processResources`, so the metadata lands on the main resources classpath automatically.

## Plugin ID

`dev.oz.graalvm-reachability`

## Local usage

If you want to test from another Gradle build in the same workspace, include this build and apply the plugin:

```groovy
// settings.gradle
pluginManagement {
    includeBuild("../graalvm-reachability-plugin")
}
```

```groovy
// build.gradle
plugins {
    id 'dev.oz.graalvm-reachability'
}

reachabilityMetadata {
    // Optional local snapshot root; may point either to repo root or repoRoot/metadata
    // localMetadataDirectory = layout.projectDirectory.dir("../graalvm-reachability-metadata")

    // Optional: override defaults
    // configurationName = "runtimeClasspath"
    // failOnMissingMetadata = false
}
```

Run:

```bash
./gradlew generateReachabilityMetadata
```
