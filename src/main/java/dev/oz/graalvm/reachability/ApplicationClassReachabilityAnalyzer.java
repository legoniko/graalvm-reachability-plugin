package dev.oz.graalvm.reachability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

final class ApplicationClassReachabilityAnalyzer {

    private static final Set<String> SPRING_STEREOTYPE_ANNOTATIONS = Set.of(
            "Lorg/springframework/stereotype/Component;",
            "Lorg/springframework/stereotype/Service;",
            "Lorg/springframework/stereotype/Repository;",
            "Lorg/springframework/stereotype/Controller;",
            "Lorg/springframework/context/annotation/Configuration;",
            "Lorg/springframework/web/bind/annotation/RestController;",
            "Lorg/springframework/boot/autoconfigure/SpringBootApplication;",
            "Lorg/springframework/boot/context/properties/ConfigurationProperties;"
    );

    private static final Set<String> SPRING_PROXY_TRIGGER_ANNOTATIONS = Set.of(
            "Lorg/springframework/transaction/annotation/Transactional;",
            "Lorg/springframework/scheduling/annotation/Async;",
            "Lorg/springframework/cache/annotation/Cacheable;",
            "Lorg/springframework/cache/annotation/CachePut;",
            "Lorg/springframework/cache/annotation/CacheEvict;"
    );

    private static final Set<String> SPRING_SECURITY_ANNOTATIONS = Set.of(
            "Lorg/springframework/security/access/prepost/PreAuthorize;",
            "Lorg/springframework/security/access/prepost/PostAuthorize;",
            "Lorg/springframework/security/access/annotation/Secured;",
            "Lorg/springframework/security/config/annotation/method/configuration/EnableMethodSecurity;",
            "Lorg/springframework/security/config/annotation/web/configuration/EnableWebSecurity;",
            "Ljakarta/annotation/security/RolesAllowed;",
            "Ljavax/annotation/security/RolesAllowed;"
    );

    private static final String JACKSON_ANNOTATION_PREFIX = "Lcom/fasterxml/jackson/annotation/";
    private static final String JACKSON_DATABIND_ANNOTATION_PREFIX = "Lcom/fasterxml/jackson/databind/annotation/";
    private static final String SPRING_WEB_MAPPING_PREFIX = "Lorg/springframework/web/bind/annotation/";

    private ApplicationClassReachabilityAnalyzer() {
    }

    static ObjectNode analyze(Set<File> classDirectories, ObjectMapper objectMapper) {
        Map<String, ClassReflectionHints> hintsByType = new LinkedHashMap<>();
        for (File classDirectory : classDirectories) {
            if (classDirectory == null) {
                continue;
            }
            Path classDirectoryPath = classDirectory.toPath();
            if (!Files.exists(classDirectoryPath) || !Files.isDirectory(classDirectoryPath)) {
                continue;
            }

            try (Stream<Path> pathStream = Files.walk(classDirectoryPath)) {
                pathStream
                        .filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".class"))
                        .forEach(path -> inspectClass(path, hintsByType));
            } catch (IOException ignored) {
                // Best effort: metadata generation should continue even if one classes dir cannot be scanned.
            }
        }
        return toMetadataDocument(hintsByType, objectMapper);
    }

    private static void inspectClass(Path classFile, Map<String, ClassReflectionHints> hintsByType) {
        try (InputStream in = Files.newInputStream(classFile)) {
            ClassReader classReader = new ClassReader(in);
            ClassAnalysisVisitor visitor = new ClassAnalysisVisitor();
            classReader.accept(visitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            visitor.toReflectionHints().ifPresent(hints ->
                    hintsByType.merge(
                            hints.className(),
                            hints,
                            (existing, additional) -> {
                                existing.merge(additional);
                                return existing;
                            }
                    )
            );
        } catch (IOException ignored) {
            // Best effort per class file.
        }
    }

    private static ObjectNode toMetadataDocument(Map<String, ClassReflectionHints> hintsByType, ObjectMapper objectMapper) {
        ObjectNode document = objectMapper.createObjectNode();
        if (hintsByType.isEmpty()) {
            return document;
        }

        ArrayNode reflectionEntries = document.putArray("reflection");
        hintsByType.values().forEach(hints -> {
            ObjectNode reflectionEntry = reflectionEntries.addObject();
            reflectionEntry.put("type", hints.className());
            reflectionEntry.put("allDeclaredConstructors", true);
            if (hints.allDeclaredFields()) {
                reflectionEntry.put("allDeclaredFields", true);
            }

            if (!hints.methods().isEmpty()) {
                ArrayNode methods = reflectionEntry.putArray("methods");
                hints.methods().stream()
                        .sorted(Comparator.comparing(MethodSignature::sortKey))
                        .forEach(signature -> {
                            ObjectNode method = methods.addObject();
                            method.put("name", signature.name());
                            ArrayNode parameterTypes = method.putArray("parameterTypes");
                            signature.parameterTypes().forEach(parameterTypes::add);
                        });
            }
        });
        return document;
    }

    private static final class ClassAnalysisVisitor extends ClassVisitor {

        private String className;
        private int classAccess;
        private boolean candidateForReflection;
        private boolean hasJacksonAnnotations;
        private final Set<MethodSignature> methodSignatures = new LinkedHashSet<>();

        private ClassAnalysisVisitor() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            this.className = name == null ? null : name.replace('/', '.');
            this.classAccess = access;
            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            registerClassAnnotation(descriptor);
            return super.visitAnnotation(descriptor, visible);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            FieldVisitor delegate = super.visitField(access, name, descriptor, signature, value);
            return new FieldVisitor(Opcodes.ASM9, delegate) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotationDescriptor, boolean visible) {
                    if (isJacksonAnnotation(annotationDescriptor)) {
                        hasJacksonAnnotations = true;
                        candidateForReflection = true;
                    }
                    return super.visitAnnotation(annotationDescriptor, visible);
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            MethodVisitor delegate = super.visitMethod(access, name, descriptor, signature, exceptions);
            MethodSignature methodSignature = methodSignature(name, descriptor);
            if (isSetterCandidate(access, name, descriptor)) {
                methodSignatures.add(methodSignature);
            }

            return new MethodVisitor(Opcodes.ASM9, delegate) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotationDescriptor, boolean visible) {
                    if (isJacksonAnnotation(annotationDescriptor)) {
                        hasJacksonAnnotations = true;
                        candidateForReflection = true;
                        methodSignatures.add(methodSignature);
                    } else if (isMethodLevelTrigger(annotationDescriptor)) {
                        candidateForReflection = true;
                        methodSignatures.add(methodSignature);
                    }
                    return super.visitAnnotation(annotationDescriptor, visible);
                }

                @Override
                public AnnotationVisitor visitParameterAnnotation(int parameter, String annotationDescriptor, boolean visible) {
                    if (isJacksonAnnotation(annotationDescriptor) || isMethodLevelTrigger(annotationDescriptor)) {
                        candidateForReflection = true;
                        if (isJacksonAnnotation(annotationDescriptor)) {
                            hasJacksonAnnotations = true;
                        }
                        methodSignatures.add(methodSignature);
                    }
                    return super.visitParameterAnnotation(parameter, annotationDescriptor, visible);
                }
            };
        }

        private void registerClassAnnotation(String descriptor) {
            if (isJacksonAnnotation(descriptor)) {
                hasJacksonAnnotations = true;
                candidateForReflection = true;
                return;
            }
            if (SPRING_STEREOTYPE_ANNOTATIONS.contains(descriptor)
                    || SPRING_PROXY_TRIGGER_ANNOTATIONS.contains(descriptor)
                    || SPRING_SECURITY_ANNOTATIONS.contains(descriptor)) {
                candidateForReflection = true;
            }
        }

        private Optional<ClassReflectionHints> toReflectionHints() {
            if (className == null || isInterfaceOrAnnotation()) {
                return Optional.empty();
            }
            if (!candidateForReflection) {
                return Optional.empty();
            }

            ClassReflectionHints hints = new ClassReflectionHints(className);
            hints.setAllDeclaredFields(hasJacksonAnnotations);
            hints.methods().addAll(methodSignatures);
            return Optional.of(hints);
        }

        private boolean isInterfaceOrAnnotation() {
            return (classAccess & Opcodes.ACC_INTERFACE) != 0 || (classAccess & Opcodes.ACC_ANNOTATION) != 0;
        }
    }

    private static boolean isJacksonAnnotation(String descriptor) {
        return descriptor != null
                && (descriptor.startsWith(JACKSON_ANNOTATION_PREFIX) || descriptor.startsWith(JACKSON_DATABIND_ANNOTATION_PREFIX));
    }

    private static boolean isMethodLevelTrigger(String descriptor) {
        if (descriptor == null) {
            return false;
        }
        if (SPRING_PROXY_TRIGGER_ANNOTATIONS.contains(descriptor) || SPRING_SECURITY_ANNOTATIONS.contains(descriptor)) {
            return true;
        }
        return descriptor.startsWith(SPRING_WEB_MAPPING_PREFIX) && descriptor.endsWith("Mapping;");
    }

    private static boolean isSetterCandidate(int access, String methodName, String methodDescriptor) {
        if (methodName == null || methodDescriptor == null) {
            return false;
        }
        if ((access & Opcodes.ACC_STATIC) != 0 || (access & Opcodes.ACC_PRIVATE) != 0) {
            return false;
        }
        if (!methodName.startsWith("set") || methodName.length() <= 3) {
            return false;
        }

        Type[] argumentTypes = Type.getArgumentTypes(methodDescriptor);
        Type returnType = Type.getReturnType(methodDescriptor);
        return argumentTypes.length == 1 && returnType.getSort() == Type.VOID;
    }

    private static MethodSignature methodSignature(String methodName, String methodDescriptor) {
        List<String> parameterTypes = Arrays.stream(Type.getArgumentTypes(methodDescriptor))
                .map(Type::getClassName)
                .toList();
        return new MethodSignature(methodName, parameterTypes);
    }

    private static final class ClassReflectionHints {
        private final String className;
        private boolean allDeclaredFields;
        private final Set<MethodSignature> methods = new LinkedHashSet<>();

        private ClassReflectionHints(String className) {
            this.className = className;
        }

        private void merge(ClassReflectionHints other) {
            this.allDeclaredFields = this.allDeclaredFields || other.allDeclaredFields;
            this.methods.addAll(other.methods);
        }

        private String className() {
            return className;
        }

        private boolean allDeclaredFields() {
            return allDeclaredFields;
        }

        private void setAllDeclaredFields(boolean allDeclaredFields) {
            this.allDeclaredFields = allDeclaredFields;
        }

        private Set<MethodSignature> methods() {
            return methods;
        }
    }

    private record MethodSignature(String name, List<String> parameterTypes) {
        private String sortKey() {
            return name + "|" + String.join(",", parameterTypes);
        }
    }
}
