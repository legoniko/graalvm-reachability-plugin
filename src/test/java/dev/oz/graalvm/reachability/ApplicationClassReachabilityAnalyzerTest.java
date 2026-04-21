package dev.oz.graalvm.reachability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplicationClassReachabilityAnalyzerTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void capturesSpringStereotypeAndMethodLevelHints() throws Exception {
        Path classRoot = Files.createDirectories(tempDir.resolve("classes"));
        writeClass(
                classRoot,
                "com/example/demo/ServiceComponent",
                List.of("Lorg/springframework/stereotype/Service;"),
                List.of(),
                List.of(
                        MethodDefinition.constructor(),
                        new MethodDefinition(
                                Opcodes.ACC_PUBLIC,
                                "setName",
                                "(Ljava/lang/String;)V",
                                List.of()
                        ),
                        new MethodDefinition(
                                Opcodes.ACC_PUBLIC,
                                "doWork",
                                "()V",
                                List.of("Lorg/springframework/transaction/annotation/Transactional;")
                        )
                )
        );

        ObjectNode metadata = ApplicationClassReachabilityAnalyzer.analyze(Set.of(classRoot.toFile()), OBJECT_MAPPER);

        assertTrue(metadata.has("reflection"));
        ArrayNode reflection = (ArrayNode) metadata.get("reflection");
        assertEquals(1, reflection.size());

        ObjectNode entry = (ObjectNode) reflection.get(0);
        assertEquals("com.example.demo.ServiceComponent", entry.get("type").asText());
        assertTrue(entry.get("allDeclaredConstructors").asBoolean());
        assertFalse(entry.has("allDeclaredFields"));
        assertTrue(hasMethod(entry, "setName", List.of("java.lang.String")));
        assertTrue(hasMethod(entry, "doWork", List.of()));
    }

    @Test
    void capturesJacksonAnnotatedFieldsAndSetters() throws Exception {
        Path classRoot = Files.createDirectories(tempDir.resolve("jackson-classes"));
        writeClass(
                classRoot,
                "com/example/demo/UserDto",
                List.of(),
                List.of(
                        new FieldDefinition(
                                Opcodes.ACC_PRIVATE,
                                "name",
                                "Ljava/lang/String;",
                                List.of("Lcom/fasterxml/jackson/annotation/JsonProperty;")
                        )
                ),
                List.of(
                        MethodDefinition.constructor(),
                        new MethodDefinition(
                                Opcodes.ACC_PUBLIC,
                                "setName",
                                "(Ljava/lang/String;)V",
                                List.of()
                        )
                )
        );

        ObjectNode metadata = ApplicationClassReachabilityAnalyzer.analyze(Set.of(classRoot.toFile()), OBJECT_MAPPER);
        ArrayNode reflection = (ArrayNode) metadata.get("reflection");
        assertEquals(1, reflection.size());

        ObjectNode entry = (ObjectNode) reflection.get(0);
        assertEquals("com.example.demo.UserDto", entry.get("type").asText());
        assertTrue(entry.get("allDeclaredConstructors").asBoolean());
        assertTrue(entry.get("allDeclaredFields").asBoolean());
        assertTrue(hasMethod(entry, "setName", List.of("java.lang.String")));
    }

    private static void writeClass(
            Path classRoot,
            String internalName,
            List<String> classAnnotations,
            List<FieldDefinition> fields,
            List<MethodDefinition> methods
    ) throws IOException {
        byte[] bytecode = buildClass(internalName, classAnnotations, fields, methods);
        Path target = classRoot.resolve(internalName + ".class");
        Files.createDirectories(target.getParent());
        Files.write(target, bytecode);
    }

    private static byte[] buildClass(
            String internalName,
            List<String> classAnnotations,
            List<FieldDefinition> fields,
            List<MethodDefinition> methods
    ) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);

        for (String annotationDescriptor : classAnnotations) {
            AnnotationVisitor annotationVisitor = writer.visitAnnotation(annotationDescriptor, true);
            annotationVisitor.visitEnd();
        }

        for (FieldDefinition field : fields) {
            FieldVisitor fieldVisitor = writer.visitField(field.access(), field.name(), field.descriptor(), null, null);
            for (String annotationDescriptor : field.annotationDescriptors()) {
                AnnotationVisitor annotationVisitor = fieldVisitor.visitAnnotation(annotationDescriptor, true);
                annotationVisitor.visitEnd();
            }
            fieldVisitor.visitEnd();
        }

        for (MethodDefinition method : methods) {
            MethodVisitor methodVisitor = writer.visitMethod(method.access(), method.name(), method.descriptor(), null, null);
            for (String annotationDescriptor : method.annotationDescriptors()) {
                AnnotationVisitor annotationVisitor = methodVisitor.visitAnnotation(annotationDescriptor, true);
                annotationVisitor.visitEnd();
            }

            methodVisitor.visitCode();
            if ("<init>".equals(method.name())) {
                methodVisitor.visitVarInsn(Opcodes.ALOAD, 0);
                methodVisitor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            }
            emitReturn(methodVisitor, Type.getReturnType(method.descriptor()));
            methodVisitor.visitEnd();
        }

        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void emitReturn(MethodVisitor methodVisitor, Type returnType) {
        switch (returnType.getSort()) {
            case Type.VOID -> methodVisitor.visitInsn(Opcodes.RETURN);
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> {
                methodVisitor.visitInsn(Opcodes.ICONST_0);
                methodVisitor.visitInsn(Opcodes.IRETURN);
            }
            case Type.FLOAT -> {
                methodVisitor.visitInsn(Opcodes.FCONST_0);
                methodVisitor.visitInsn(Opcodes.FRETURN);
            }
            case Type.LONG -> {
                methodVisitor.visitInsn(Opcodes.LCONST_0);
                methodVisitor.visitInsn(Opcodes.LRETURN);
            }
            case Type.DOUBLE -> {
                methodVisitor.visitInsn(Opcodes.DCONST_0);
                methodVisitor.visitInsn(Opcodes.DRETURN);
            }
            default -> {
                methodVisitor.visitInsn(Opcodes.ACONST_NULL);
                methodVisitor.visitInsn(Opcodes.ARETURN);
            }
        }
    }

    private static boolean hasMethod(ObjectNode reflectionEntry, String methodName, List<String> parameterTypes) {
        JsonNode methodsNode = reflectionEntry.get("methods");
        if (methodsNode == null || !methodsNode.isArray()) {
            return false;
        }
        for (JsonNode methodNode : methodsNode) {
            if (!methodName.equals(methodNode.path("name").asText())) {
                continue;
            }
            JsonNode parameterTypesNode = methodNode.path("parameterTypes");
            if (!parameterTypesNode.isArray() || parameterTypesNode.size() != parameterTypes.size()) {
                continue;
            }

            boolean matches = true;
            for (int i = 0; i < parameterTypes.size(); i++) {
                if (!parameterTypes.get(i).equals(parameterTypesNode.get(i).asText())) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                return true;
            }
        }
        return false;
    }

    private record MethodDefinition(int access, String name, String descriptor, List<String> annotationDescriptors) {
        private static MethodDefinition constructor() {
            return new MethodDefinition(Opcodes.ACC_PUBLIC, "<init>", "()V", List.of());
        }
    }

    private record FieldDefinition(int access, String name, String descriptor, List<String> annotationDescriptors) {
    }
}
