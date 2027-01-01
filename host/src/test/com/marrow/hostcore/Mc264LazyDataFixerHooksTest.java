package com.marrow.hostcore;

import com.marrow.hostcore.HostCoreAgent.Mc264ClassTransformer;
import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;

/** Every data fixer use in the real 26.4.1 classes goes to the lazy stand-in. */
public final class Mc264LazyDataFixerHooksTest {
    private static int checks;

    private Mc264LazyDataFixerHooksTest() {}

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private static long calls(ClassModel model, String owner) {
        return model.methods().stream().flatMap(m -> m.code().stream()).flatMap(c -> c.elementStream())
            .filter(e -> e instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner)).count();
    }

    private static boolean readsSchemaCheck(ClassModel model) {
        return model.methods().stream().flatMap(m -> m.code().stream()).flatMap(c -> c.elementStream())
            .anyMatch(e -> e instanceof FieldInstruction f && f.name().equalsString("CHECK_DATA_FIXER_SCHEMA"));
    }

    private static int realClasses() throws Exception {
        String jar = System.getenv("MARROW_MC264_JAR");
        Path primary = jar == null || jar.isBlank() ? Path.of("host/build/mc-cache/26.4.1/client.jar") : Path.of(jar);
        var urls = new ArrayList<URL>();
        if (Files.isRegularFile(primary)) urls.add(primary.toUri().toURL());
        for (String part : System.getenv().getOrDefault("MARROW_MC264_CP", "").split(Pattern.quote(File.pathSeparator))) {
            if (!part.isBlank() && Files.isRegularFile(Path.of(part.trim()))) urls.add(Path.of(part.trim()).toUri().toURL());
        }
        int verified = 0;
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), Mc264LazyDataFixerHooks.class.getClassLoader())) {
            if (loader.getResource(Mc264LazyDataFixerHooks.CLS_UTIL + ".class") == null) return 0;
            var resolver = ClassFileHooker.offlineResolver(ClassFileHooker.resolverFor(loader));
            for (boolean server : new boolean[] {false, true}) {
                var tx = new Mc264ClassTransformer(server, false, true, true, new HostDiagRing());
                for (String name : Mc264LazyDataFixerHooks.targetClasses(server)) {
                    byte[] raw;
                    try (var in = loader.getResourceAsStream(name + ".class")) {
                        raw = in.readAllBytes();
                    }
                    boolean util = name.equals(Mc264LazyDataFixerHooks.CLS_UTIL);
                    ClassModel before = ClassFile.of().parse(raw);
                    long uses = calls(before, Mc264LazyDataFixerHooks.DATA_FIXERS);
                    check(util ? readsSchemaCheck(before) : uses > 0, "vanilla use in " + name);
                    byte[] out = tx.transform(loader, name, null, null, raw);
                    check(out != null, "patched " + name);
                    ClassModel after = ClassFile.of().parse(out);
                    if (util) {
                        check(!readsSchemaCheck(after), "schema check off");
                    } else {
                        check(calls(after, Mc264LazyDataFixerHooks.DATA_FIXERS) == 0
                            && calls(after, Mc264LazyDataFixerHooks.LAZY) == uses, "every use redirected in " + name);
                    }
                    // Ignore pre-existing VerifyErrors from libraries omitted on the slim 18-JAR
                    // compile-only MARROW_MC264_CP (for example joptsimple in client/main/Main).
                    var baseline = new java.util.HashSet<String>();
                    for (VerifyError e : ClassFileHooker.verify(raw, resolver)) {
                        baseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                    }
                    var errors = ClassFileHooker.verify(out, resolver).stream()
                        .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                        .toList();
                    check(errors.isEmpty(), name + " " + errors);
                    check(Mc264LazyDataFixerHooks.patchClass(name, out, server, resolver) == null,
                        "idempotent re-transform for " + name);
                    verified++;
                }
                check(!tx.hasPatchSetFailure(Mc264ClassTransformer.PATCH_SET_LAZY_DATA_FIXERS), "patch failure");
            }
        }
        return verified;
    }

    public static void main(String[] args) throws Exception {
        for (boolean server : new boolean[] {false, true}) {
            check(Mc264LazyDataFixerHooks.patchClass("java/lang/String", new byte[4], server, null) == null, "other class");
            check(Mc264LazyDataFixerHooks.targetClasses(server).contains("net/minecraft/client/Minecraft") != server,
                "client classes on the client only");
        }
        int verified = realClasses();
        System.out.println("[Mc264LazyDataFixerHooksTest] PASS (" + checks + " checks, real264ClassesVerified=" + verified + ")");
    }
}
