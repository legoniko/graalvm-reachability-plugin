package dev.oz.graalvm.reachability;

record DependencyCoordinate(String groupId, String artifactId, String version) {

    String ga() {
        return groupId + ":" + artifactId;
    }

    String gav() {
        return groupId + ":" + artifactId + ":" + version;
    }

    String repositoryPath() {
        return groupId + "/" + artifactId;
    }
}
