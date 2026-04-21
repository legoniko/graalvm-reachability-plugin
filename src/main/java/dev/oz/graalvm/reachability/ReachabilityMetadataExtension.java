package dev.oz.graalvm.reachability;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;

public abstract class ReachabilityMetadataExtension {

    public abstract Property<String> getRepositoryBaseUrl();

    public abstract Property<String> getConfigurationName();

    public abstract DirectoryProperty getLocalMetadataDirectory();

    public abstract DirectoryProperty getCacheDirectory();

    public abstract DirectoryProperty getOutputDirectory();

    public abstract Property<Boolean> getFailOnMissingMetadata();
}
