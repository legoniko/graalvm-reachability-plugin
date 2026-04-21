package dev.oz.graalvm.reachability;

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;

public class GraalvmReachabilityPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        ReachabilityMetadataExtension extension = project.getExtensions()
                .create("reachabilityMetadata", ReachabilityMetadataExtension.class);

        extension.getRepositoryBaseUrl()
                .convention("https://raw.githubusercontent.com/oracle/graalvm-reachability-metadata/master/metadata");
        extension.getConfigurationName().convention("runtimeClasspath");
        extension.getFailOnMissingMetadata().convention(false);
        extension.getCacheDirectory().convention(
                project.getRootProject().getLayout().getProjectDirectory().dir(".gradle/graalvm-reachability-cache")
        );
        extension.getOutputDirectory().convention(
                project.getLayout().getBuildDirectory().dir("generated/resources/graalvm-reachability")
        );

        TaskProvider<GenerateReachabilityMetadataTask> generateTask = project.getTasks()
                .register("generateReachabilityMetadata", GenerateReachabilityMetadataTask.class, task -> {
                    task.setGroup("build");
                    task.setDescription("Generates merged reachability-metadata.json from curated dependency metadata.");
                    task.getRepositoryBaseUrl().convention(extension.getRepositoryBaseUrl());
                    task.getConfigurationName().convention(extension.getConfigurationName());
                    task.getLocalMetadataDirectory().convention(extension.getLocalMetadataDirectory());
                    task.getCacheDirectory().convention(extension.getCacheDirectory());
                    task.getOutputDirectory().convention(extension.getOutputDirectory());
                    task.getFailOnMissingMetadata().convention(extension.getFailOnMissingMetadata());
                });

        project.getPluginManager().withPlugin("java", appliedPlugin -> {
            JavaPluginExtension javaExtension = project.getExtensions().getByType(JavaPluginExtension.class);
            SourceSetContainer sourceSets = javaExtension.getSourceSets();
            SourceSet main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME);
            generateTask.configure(task -> {
                task.getApplicationClassDirectories().from(main.getOutput().getClassesDirs());
                task.dependsOn(project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME));
            });
            main.getResources().srcDir(generateTask.flatMap(GenerateReachabilityMetadataTask::getOutputDirectory));

            project.getTasks().named(JavaPlugin.PROCESS_RESOURCES_TASK_NAME).configure(task -> task.dependsOn(generateTask));
        });
    }
}
