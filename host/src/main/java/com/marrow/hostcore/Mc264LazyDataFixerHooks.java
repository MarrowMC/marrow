package com.marrow.hostcore;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.util.Set;

/**
 * Minecraft {@code 26.4.1} patch set that leaves the data fixers unbuilt until data from an older
 * version is read. Every {@code DataFixers} call the game makes goes to
 * {@code com.marrow.mc264.LazyDataFixers} instead.
 *
 * <p>{@code Util.fetchChoiceType} is a developer check that only logs, and it needs the newest
 * schema, so it is switched off the way {@code SharedConstants.CHECK_DATA_FIXER_SCHEMA} allows.
 */
public final class Mc264LazyDataFixerHooks {
    public static final String CLS_UTIL = "net/minecraft/util/Util";
    public static final String DATA_FIXERS = "net/minecraft/util/datafix/DataFixers";
    public static final String LAZY = "com/marrow/mc264/LazyDataFixers";
    private static final String SCHEMA_CHECK = "CHECK_DATA_FIXER_SCHEMA";

    private static final Set<String> SERVER_TARGETS = Set.of(
        CLS_UTIL,
        "net/minecraft/server/Main",
        "net/minecraft/world/level/storage/LevelStorageSource",
        "net/minecraft/world/level/storage/LevelSummary"
    );
    private static final Set<String> CLIENT_TARGETS = Set.of(
        CLS_UTIL,
        "net/minecraft/client/Minecraft",
        "net/minecraft/client/gui/screens/worldselection/OptimizeWorldScreen",
        "net/minecraft/client/gui/screens/worldselection/WorldOpenFlows",
        "net/minecraft/client/main/Main",
        "net/minecraft/world/level/storage/LevelStorageSource",
        "net/minecraft/world/level/storage/LevelSummary"
    );

    private Mc264LazyDataFixerHooks() {}

    /** Returns the classes that ask for the data fixers on this side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? SERVER_TARGETS : CLIENT_TARGETS;
    }

    /** Patches a target class, or returns {@code null} for any other class. */
    public static byte[] patchClass(
        String internalName, byte[] classBytes, boolean dedicatedServer, ClassHierarchyResolver resolver
    ) {
        if (internalName == null || classBytes == null || !targetClasses(dedicatedServer).contains(internalName)) {
            return null;
        }
        boolean util = CLS_UTIL.equals(internalName);
        int[] patched = new int[1];
        CodeTransform code = (cb, el) -> {
            if (util && el instanceof FieldInstruction fi && fi.opcode() == Opcode.GETSTATIC
                && fi.name().equalsString(SCHEMA_CHECK)) {
                cb.iconst_0();
                patched[0]++;
            } else if (!util && el instanceof InvokeInstruction inv
                && inv.owner().asInternalName().equals(DATA_FIXERS)) {
                cb.invokestatic(ClassDesc.ofInternalName(LAZY), inv.name().stringValue(), inv.typeSymbol());
                patched[0]++;
            } else {
                cb.with(el);
            }
        };
        ClassHierarchyResolver effective = resolver != null ? resolver : ClassFileHooker.resolverFor(null);
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(effective));
        byte[] out = cf.transformClass(cf.parse(classBytes), ClassTransform.transformingMethodBodies(code));
        if (patched[0] == 0) {
            throw new IllegalStateException("No data fixer use found in " + internalName);
        }
        return out;
    }
}
