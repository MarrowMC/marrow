package com.marrow.hostcore;

import static com.marrow.hostcore.Mc264JoinAccelHooks.*;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Checks the join hook table, and each redirect and accessor against the real 26.4.1 classes when they are present. */
public final class Mc264JoinAccelHooksTest {
    private record Redirect(String method, String vanillaCall, String runtimeCall) {}

    private static final Map<String, Redirect> REDIRECTS = Map.of(
        CLS_SERVER, new Redirect("waitForTasks", "parkNanos",
            "parkServer(Ljava/lang/Object;JLnet/minecraft/server/MinecraftServer;)V"),
        CLS_LEVEL_LOAD_TRACKER, new Redirect("isLevelReady", "getMillis", "closeDelayClock()J"),
        CLS_RENDER_SECTION, new Redirect("updateUploadTime", "getMillis", "sectionUploadTime()J"));
    private static final Map<String, String> ACCESSORS = Map.of(
        CLS_SERVER, "marrow$setNextTickTimeNanos(J)V",
        CLS_PACKET_PROCESSOR, "marrow$queuedPackets()Ljava/util/Queue;");
    private static int checks;

    private Mc264JoinAccelHooksTest() {}

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    private static void ownership() {
        check(targetClasses(true).isEmpty(), "a dedicated server has no joining client to hurry");
        check(targetClasses(false).equals(
            Set.of(CLS_SERVER, CLS_PACKET_PROCESSOR, CLS_LEVEL_LOAD_TRACKER, CLS_RENDER_SECTION)), "client targets");
        for (String name : targetClasses(false)) {
            check(isTargetClass(name, false) && !isTargetClass(name, true), name);
            check(patchClass(name, null, false, null) == null, name + " without bytes");
            check(patchClass(name, new byte[0], true, null) == null, name + " on a dedicated server");
        }
        check(!isTargetClass(null, false) && patchClass("other", new byte[0], false, null) == null, "non-targets");
    }

    private static Set<String> signatures(ClassModel model) {
        return model.methods().stream()
            .map(m -> m.methodName().stringValue() + m.methodType().stringValue()).collect(Collectors.toSet());
    }

    private static void verify(String name, byte[] patched, ClassHierarchyResolver resolver) {
        check(patched != null, name + " unpatched");
        var errors = ClassFileHooker.verify(patched, resolver);
        check(errors.isEmpty(), name + errors);
        ClassModel model = ClassFile.of().parse(patched);
        if (ACCESSORS.containsKey(name)) {
            check(signatures(model).contains(ACCESSORS.get(name)), name + " accessor");
        }
        Redirect redirect = REDIRECTS.get(name);
        if (redirect == null) return;
        MethodModel method = model.methods().stream()
            .filter(m -> m.methodName().equalsString(redirect.method)).findFirst().orElseThrow();
        CodeModel code = method.code().orElseThrow();
        List<InvokeInstruction> calls = code.elementStream()
            .filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast).toList();
        check(calls.stream().noneMatch(i -> i.name().equalsString(redirect.vanillaCall)), name + " kept vanilla call");
        check(calls.stream().filter(i -> i.owner().asInternalName().equals(RUNTIME))
            .map(i -> i.name().stringValue() + i.type().stringValue()).toList()
            .equals(List.of(redirect.runtimeCall)), name + " runtime call");
    }

    private static void transform(ClassLoader loader) throws IOException {
        var resolver = ClassFileHooker.offlineResolver(ClassFileHooker.resolverFor(loader));
        var client = new HostCoreAgent.Mc264ClassTransformer(false, false, true, true, new HostDiagRing());
        for (String name : targetClasses(false)) {
            byte[] original;
            try (InputStream in = loader.getResourceAsStream(name + ".class")) {
                check(in != null, "missing target " + name);
                original = in.readAllBytes();
            }
            verify(name, patchClass(name, original, false, resolver), resolver);
            verify(name, client.transform(loader, name, null, null, original), resolver);

            byte[] drifted = ClassFile.of().transformClass(ClassFile.of().parse(original), (cb, element) -> {
                if (!(element instanceof MethodModel) && !(element instanceof FieldModel)) {
                    cb.with(element);
                }
            });
            try {
                patchClass(name, drifted, false, resolver);
                throw new AssertionError(name + " accepted missing anchors");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains(name), "diagnostic names " + name);
            }
        }
        check(client.failureCount() == 0, "transform failure: " + client.firstFailure());
    }

    public static void main(String[] args) throws IOException {
        ownership();
        Path runtime = Path.of("host", "build", "core-classes-agent").resolve(RUNTIME + ".class");
        if (Files.isRegularFile(runtime)) {
            Set<String> exported = signatures(ClassFile.of().parse(runtime));
            for (Redirect redirect : REDIRECTS.values()) {
                check(exported.contains(redirect.runtimeCall), "missing " + redirect.runtimeCall);
            }
        }
        List<URL> urls = new ArrayList<>();
        for (String variable : List.of("MARROW_MC264_JAR", "MARROW_MC264_CP")) {
            String value = System.getenv(variable);
            if (value == null) continue;
            for (String entry : value.split(Pattern.quote(File.pathSeparator))) {
                if (!entry.isBlank()) urls.add(Path.of(entry.trim()).toUri().toURL());
            }
        }
        if (!urls.isEmpty()) {
            try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new))) {
                transform(loader);
            }
        }
        System.out.println("[Mc264JoinAccelHooksTest] PASS (" + checks + " checks, real264ClassesVerified="
            + (urls.isEmpty() ? 0 : targetClasses(false).size()) + ")");
    }
}
