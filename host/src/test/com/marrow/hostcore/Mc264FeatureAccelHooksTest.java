package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Verifies {@link Mc264FeatureAccelHooks} isolation, idempotency, and composition on real 26.4.1 classes. */
public final class Mc264FeatureAccelHooksTest {
    private static int checks;

    private Mc264FeatureAccelHooksTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static Path findMc264Jar() {
        String env = System.getenv("MARROW_MC264_JAR");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            Path first = Path.of(cp.split(Pattern.quote(File.pathSeparator))[0].trim());
            if (Files.isRegularFile(first)) {
                return first;
            }
        }
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "client.jar");
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static List<JarFile> openClasspathJars(Path primary) throws IOException {
        List<JarFile> jars = new ArrayList<>();
        jars.add(new JarFile(primary.toFile()));
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
                if (part.isBlank()) {
                    continue;
                }
                Path p = Path.of(part.trim());
                if (Files.isRegularFile(p) && p.toString().endsWith(".jar") && !p.equals(primary)) {
                    jars.add(new JarFile(p.toFile()));
                }
            }
        }
        return jars;
    }

    private static ClassHierarchyResolver resolverFor(List<JarFile> jars) {
        ClassHierarchyResolver fromJars = ClassHierarchyResolver.ofResourceParsing((ClassDesc cd) -> {
            String desc = cd.descriptorString();
            if (!desc.startsWith("L") || !desc.endsWith(";")) {
                return null;
            }
            String entryName = desc.substring(1, desc.length() - 1) + ".class";
            for (JarFile jf : jars) {
                JarEntry entry = jf.getJarEntry(entryName);
                if (entry != null) {
                    try {
                        return jf.getInputStream(entry);
                    } catch (IOException ignored) {
                        return null;
                    }
                }
            }
            return null;
        });
        return ClassFileHooker.offlineResolver(fromJars.orElse(ClassHierarchyResolver.defaultResolver()));
    }

    public static void main(String[] args) throws Exception {
        Set<String> targets = Mc264FeatureAccelHooks.targetClasses(false);
        check(targets.equals(Mc264FeatureAccelHooks.targetClasses(true)) && targets.size() == 7,
            "7 shared targets on client and dedicated server");
        check(Mc264FeatureAccelHooks.patchClass(null, new byte[0], false, null) == null, "null name");
        check(Mc264FeatureAccelHooks.patchClass(Mc264FeatureAccelHooks.CLS_ORE_FEATURE, null, false, null) == null,
            "null bytes");
        check(Mc264FeatureAccelHooks.patchClass("com/example/Other", new byte[0], false, null) == null, "non-target");

        // Constant-pool isolation: no direct MC/Mojang/LWJGL/reflection refs in hostcore hook classes.
        for (String suffix : List.of(
            "", "$1", "$FeatureCode", "$RegionCacheBridge", "$FeaturePaletteBridge", "$FeaturePaletteDataBridge"
        )) {
            String res = "Mc264FeatureAccelHooks" + suffix + ".class";
            try (InputStream in = Mc264FeatureAccelHooks.class.getResourceAsStream(res)) {
                check(in != null, "resource exists: " + res);
                for (var entry : ClassFile.of().parse(in.readAllBytes()).constantPool()) {
                    if (entry instanceof ClassEntry ce) {
                        String n = ce.asInternalName();
                        check(!n.contains("net/minecraft/")
                            && !n.contains("com/mojang/")
                            && !n.contains("org/lwjgl/")
                            && !n.contains("java/lang/reflect/"),
                            "forbidden ref in " + res + ": " + n);
                    }
                }
            }
        }

        Path mcJar = findMc264Jar();
        if (mcJar == null) {
            System.out.println("[Mc264FeatureAccelHooksTest] PASS (" + checks + " checks, no MC jar)");
            return;
        }
        List<JarFile> jars = openClasspathJars(mcJar);
        try {
            ClassHierarchyResolver resolver = resolverFor(jars);
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
            List<String> orders = List.of("fwc", "fcw", "wfc", "wcf", "cfw", "cwf", "cslwf", "fwlsc");
            for (String name : targets) {
                byte[] original;
                JarEntry je = jars.getFirst().getJarEntry(name + ".class");
                check(je != null, "26.4.1 entry exists: " + name);
                try (InputStream in = jars.getFirst().getInputStream(je)) {
                    original = in.readAllBytes();
                }
                for (boolean server : new boolean[] { true, false }) {
                    for (String order : orders) {
                        byte[] bytes = original;
                        for (char step : order.toCharArray()) {
                            byte[] next = switch (step) {
                                case 'f' -> Mc264FeatureAccelHooks.patchClass(name, bytes, server, resolver);
                                case 'w' -> Mc264WorldgenAccelHooks.patchClass(name, bytes, server, resolver);
                                case 's' -> Mc264StorageAccelHooks.patchClass(name, bytes, server, resolver);
                                case 'l' -> Mc264LightAccelHooks.patchClass(name, bytes, server, resolver);
                                default -> Mc264Hooks.targetClasses(server).contains(name)
                                    ? Mc264Hooks.patchClass(name, bytes, server, resolver)
                                    : null;
                            };
                            if (step == 'f') {
                                check(next != null, "feature patch applied: " + name + " " + order);
                            }
                            if (next != null) {
                                bytes = next;
                            }
                        }
                        var errors = cf.verify(bytes);
                        check(errors.isEmpty(), "verify " + name + " " + order + " server=" + server + ": " + errors);
                        check(Mc264FeatureAccelHooks.patchClass(name, bytes, server, resolver) == null,
                            "idempotent " + name + " " + order);
                    }
                }
            }
        } finally {
            for (JarFile jf : jars) {
                jf.close();
            }
        }
        System.out.println("[Mc264FeatureAccelHooksTest] PASS (" + checks + " checks)");
    }
}
