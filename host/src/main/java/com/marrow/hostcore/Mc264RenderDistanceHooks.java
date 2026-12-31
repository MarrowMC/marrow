package com.marrow.hostcore;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Strictly opt-in Minecraft {@code 26.4.1} bytecode patch set lifting the hardcoded 32-chunk real
 * render-distance ceiling up to {@value #HARD_MAX_RENDER_DISTANCE} when
 * {@code -Dmarrow.max_render_distance=<33..125>} is explicitly set.
 *
 * <p>When unset or {@code 32}, {@link #targetClasses(boolean, int)} is empty and
 * {@link #patchClass} returns {@code null}, leaving all vanilla classfiles 100% untouched.
 * {@code simulationDistance} is never modified and stays capped at {@code 32}.
 *
 * <p>The hard ceiling {@value #HARD_MAX_RENDER_DISTANCE} matches the signed-byte invariant in
 * {@code DistanceManager$FixedPlayerDistanceChunkTracker}, which stores
 * {@code defaultReturnValue = (byte) (maxDistance + 2)} ({@code 125 + 2 = 127 == Byte.MAX_VALUE}),
 * and fits in {@code ClientInformation}'s signed-byte {@code viewDistance} wire field with no
 * protocol change. {@code ChunkTaskPriorityQueue.PRIORITY_LEVEL_COUNT} is also raised to
 * {@code Math.max(ChunkLevel.MAX_LEVEL + 2, maxRenderDistance + 3)} so
 * {@code PlayerTicketTracker} levels {@code 0..maxRenderDistance} and the removal sentinel
 * {@code maxRenderDistance + 2} stay within {@code queuesPerPriority} bounds.
 */
public final class Mc264RenderDistanceHooks {
    /** Host-only JVM system property configuring the opt-in real render-distance ceiling. */
    public static final String PROP_MAX_RENDER_DISTANCE = "marrow.max_render_distance";
    /** Vanilla default render-distance ceiling (no bytecode patches applied). */
    public static final int DEFAULT_MAX_RENDER_DISTANCE = 32;
    /** Highest render distance safe without widening {@code FixedPlayerDistanceChunkTracker}'s signed byte. */
    public static final int HARD_MAX_RENDER_DISTANCE = 125;

    /** Common target: {@code DistanceManager.<init>} {@code PlayerTicketTracker} cap. */
    public static final String CLS_DISTANCE_MANAGER = "net/minecraft/server/level/DistanceManager";
    /** Common target: {@code ChunkMap.setServerViewDistance(int)} {@code Math.clamp} cap. */
    public static final String CLS_CHUNK_MAP = "net/minecraft/server/level/ChunkMap";
    /** Common target: {@code ChunkTaskPriorityQueue.<clinit>} {@code PRIORITY_LEVEL_COUNT} floor. */
    public static final String CLS_CHUNK_TASK_PRIORITY_QUEUE =
        "net/minecraft/server/level/ChunkTaskPriorityQueue";
    /** Client-only target: {@code Options.<init>} {@code options.renderDistance} {@code IntRange} cap. */
    public static final String CLS_OPTIONS = "net/minecraft/client/Options";

    private static final String CLS_PLAYER_TICKET_TRACKER =
        "net/minecraft/server/level/DistanceManager$PlayerTicketTracker";
    private static final String DESC_PLAYER_TICKET_TRACKER_INIT =
        "(Lnet/minecraft/server/level/DistanceManager;I)V";
    private static final String CLS_INT_RANGE = "net/minecraft/client/OptionInstance$IntRange";
    private static final String DESC_INT_RANGE_INIT = "(IIZ)V";
    private static final ClassDesc CD_MATH = ClassDesc.ofInternalName("java/lang/Math");
    private static final MethodTypeDesc MTD_MATH_MAX_II = MethodTypeDesc.ofDescriptor("(II)I");

    private static final Set<String> SERVER_TARGETS = Set.of(
        CLS_DISTANCE_MANAGER,
        CLS_CHUNK_MAP,
        CLS_CHUNK_TASK_PRIORITY_QUEUE
    );
    private static final Set<String> CLIENT_TARGETS = Set.of(
        CLS_DISTANCE_MANAGER,
        CLS_CHUNK_MAP,
        CLS_CHUNK_TASK_PRIORITY_QUEUE,
        CLS_OPTIONS
    );

    private static volatile boolean warnedOnce;

    private Mc264RenderDistanceHooks() {}

    /**
     * Parses and validates {@code -Dmarrow.max_render_distance}. Blank/null or non-integer values
     * return {@value #DEFAULT_MAX_RENDER_DISTANCE}; values outside
     * {@code [32, 125]} are clamped to that range. Invalid and clamped values invoke {@code warn}.
     */
    public static int parseMaxRenderDistance(String raw, Consumer<String> warn) {
        if (raw == null) {
            return DEFAULT_MAX_RENDER_DISTANCE;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return DEFAULT_MAX_RENDER_DISTANCE;
        }
        final int parsed;
        try {
            parsed = Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            if (warn != null) {
                warn.accept("Invalid " + PROP_MAX_RENDER_DISTANCE + "='" + trimmed
                    + "'; keeping vanilla default " + DEFAULT_MAX_RENDER_DISTANCE);
            }
            return DEFAULT_MAX_RENDER_DISTANCE;
        }
        if (parsed < DEFAULT_MAX_RENDER_DISTANCE) {
            if (warn != null) {
                warn.accept(PROP_MAX_RENDER_DISTANCE + "=" + parsed
                    + " is below vanilla " + DEFAULT_MAX_RENDER_DISTANCE
                    + "; clamping to " + DEFAULT_MAX_RENDER_DISTANCE);
            }
            return DEFAULT_MAX_RENDER_DISTANCE;
        }
        if (parsed > HARD_MAX_RENDER_DISTANCE) {
            if (warn != null) {
                warn.accept(PROP_MAX_RENDER_DISTANCE + "=" + parsed
                    + " exceeds safe signed-byte limit " + HARD_MAX_RENDER_DISTANCE
                    + "; clamping to " + HARD_MAX_RENDER_DISTANCE);
            }
            return HARD_MAX_RENDER_DISTANCE;
        }
        return parsed;
    }

    /**
     * Reads the effective render-distance ceiling with precedence
     * {@code -Dmarrow.max_render_distance > vessel.bcfg > 32}, warning at most once.
     */
    public static int configuredMaxRenderDistance() {
        String jvmProp = System.getProperty(PROP_MAX_RENDER_DISTANCE);
        String raw = (jvmProp != null && !jvmProp.trim().isEmpty())
            ? jvmProp
            : PerfAccelConfig.vesselMaxRenderDistanceRaw();
        return parseMaxRenderDistance(raw, msg -> {
            if (!warnedOnce) {
                warnedOnce = true;
                System.err.println("[Marrow WARN] MAX_RENDER_DISTANCE: " + msg);
            }
        });
    }

    /** Returns the target class set for {@code maxRenderDistance} (empty when {@code <= 32}). */
    public static Set<String> targetClasses(boolean dedicatedServer, int maxRenderDistance) {
        if (maxRenderDistance <= DEFAULT_MAX_RENDER_DISTANCE) {
            return Set.of();
        }
        return dedicatedServer ? SERVER_TARGETS : CLIENT_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is targeted for the given mode and cap. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer, int maxRenderDistance) {
        return internalName != null && targetClasses(dedicatedServer, maxRenderDistance).contains(internalName);
    }

    /**
     * Patches one target classfile to raise the render-distance ceiling to
     * {@code clamp(maxRenderDistance, 32, 125)}, or returns {@code null} when disabled
     * ({@code <= 32}), untargeted, or given {@code null} bytes.
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        int maxRenderDistance,
        ClassHierarchyResolver resolver
    ) {
        if (internalName == null || classBytes == null || maxRenderDistance <= DEFAULT_MAX_RENDER_DISTANCE) {
            return null;
        }
        int cap = Math.min(HARD_MAX_RENDER_DISTANCE, maxRenderDistance);
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.resolverFor(null);
        return switch (internalName) {
            case CLS_DISTANCE_MANAGER -> patchDistanceManager(classBytes, cap, eff);
            case CLS_CHUNK_MAP -> patchChunkMap(classBytes, cap, eff);
            case CLS_CHUNK_TASK_PRIORITY_QUEUE -> patchChunkTaskPriorityQueue(classBytes, cap, eff);
            case CLS_OPTIONS -> dedicatedServer ? null : patchOptions(classBytes, cap, eff);
            default -> null;
        };
    }

    private static ClassFile classFileFor(ClassHierarchyResolver resolver) {
        return ClassFile.of(
            ClassFile.StackMapsOption.GENERATE_STACK_MAPS,
            ClassFile.ClassHierarchyResolverOption.of(resolver)
        );
    }

    private static boolean isBipush32(CodeElement el) {
        return el instanceof ConstantInstruction.ArgumentConstantInstruction aci
            && aci.opcode() == Opcode.BIPUSH
            && aci.constantValue() == DEFAULT_MAX_RENDER_DISTANCE;
    }

    private static Instruction nextInstruction(List<CodeElement> elems, int fromIdx) {
        for (int i = fromIdx + 1; i < elems.size(); i++) {
            if (elems.get(i) instanceof Instruction ins) {
                return ins;
            }
        }
        return null;
    }

    private static byte[] patchBipush32BeforeInvoke(
        byte[] classBytes,
        int cap,
        ClassHierarchyResolver resolver,
        String targetClass,
        String methodName,
        String methodDesc,
        Opcode invokeOp,
        String invokeOwner,
        String invokeName,
        String invokeDesc
    ) {
        ClassFile cf = classFileFor(resolver);
        ClassModel model = cf.parse(classBytes);
        int[] replaced = new int[1];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && methodName.equals(mm.methodName().stringValue())
                && (methodDesc == null || methodDesc.equals(mm.methodType().stringValue()))) {
                cb.transformMethod(mm, (mb, me) -> {
                    if (me instanceof CodeModel cm) {
                        List<CodeElement> elems = cm.elementList();
                        mb.transformCode(cm, new java.lang.classfile.CodeTransform() {
                            private int idx;

                            @Override
                            public void accept(java.lang.classfile.CodeBuilder code, CodeElement el) {
                                int cur = idx++;
                                if (isBipush32(el)
                                    && nextInstruction(elems, cur) instanceof InvokeInstruction inv
                                    && inv.opcode() == invokeOp
                                    && invokeOwner.equals(inv.owner().asInternalName())
                                    && invokeName.equals(inv.name().stringValue())
                                    && invokeDesc.equals(inv.typeSymbol().descriptorString())) {
                                    code.bipush(cap);
                                    replaced[0]++;
                                    return;
                                }
                                code.with(el);
                            }
                        });
                        return;
                    }
                    mb.with(me);
                });
                return;
            }
            cb.with(ce);
        });
        if (replaced[0] != 1) {
            throw new IllegalStateException(
                "Expected 1 bipush 32 before " + invokeOwner + "." + invokeName
                    + " in " + targetClass + "." + methodName + ", found " + replaced[0]);
        }
        return out;
    }

    private static byte[] patchDistanceManager(byte[] classBytes, int cap, ClassHierarchyResolver resolver) {
        return patchBipush32BeforeInvoke(
            classBytes, cap, resolver,
            CLS_DISTANCE_MANAGER, "<init>", null,
            Opcode.INVOKESPECIAL, CLS_PLAYER_TICKET_TRACKER, "<init>", DESC_PLAYER_TICKET_TRACKER_INIT
        );
    }

    private static byte[] patchChunkMap(byte[] classBytes, int cap, ClassHierarchyResolver resolver) {
        return patchBipush32BeforeInvoke(
            classBytes, cap, resolver,
            CLS_CHUNK_MAP, "setServerViewDistance", "(I)V",
            Opcode.INVOKESTATIC, "java/lang/Math", "clamp", "(JII)I"
        );
    }

    private static byte[] patchChunkTaskPriorityQueue(byte[] classBytes, int cap, ClassHierarchyResolver resolver) {
        int minLevels = cap + 3; // covers 0..cap and PlayerTicketTracker removal sentinel cap + 2
        ClassFile cf = classFileFor(resolver);
        ClassModel model = cf.parse(classBytes);
        int[] patched = new int[1];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "<clinit>".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue())) {
                cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof FieldInstruction fi
                        && fi.opcode() == Opcode.PUTSTATIC
                        && CLS_CHUNK_TASK_PRIORITY_QUEUE.equals(fi.owner().asInternalName())
                        && "PRIORITY_LEVEL_COUNT".equals(fi.name().stringValue())
                        && "I".equals(fi.typeSymbol().descriptorString())) {
                        code.loadConstant(minLevels);
                        code.invokestatic(CD_MATH, "max", MTD_MATH_MAX_II);
                        patched[0]++;
                    }
                    code.with(el);
                }));
                return;
            }
            cb.with(ce);
        });
        if (patched[0] != 1) {
            throw new IllegalStateException(
                "Expected 1 putstatic PRIORITY_LEVEL_COUNT in "
                    + CLS_CHUNK_TASK_PRIORITY_QUEUE + ".<clinit>, found " + patched[0]);
        }
        return out;
    }

    private static byte[] patchOptions(byte[] classBytes, int cap, ClassHierarchyResolver resolver) {
        ClassFile cf = classFileFor(resolver);
        ClassModel model = cf.parse(classBytes);
        int[] replaced = new int[1];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "<init>".equals(mm.methodName().stringValue())) {
                boolean[] inRenderDistance = new boolean[1];
                cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof ConstantInstruction.LoadConstantInstruction lci
                        && "options.renderDistance".equals(lci.constantValue())) {
                        inRenderDistance[0] = true;
                    } else if (inRenderDistance[0] && isBipush32(el)) {
                        // Leaves the < 1 GB heap branch (bipush 16) and options.simulationDistance untouched.
                        code.bipush(cap);
                        replaced[0]++;
                        return;
                    } else if (inRenderDistance[0]
                        && el instanceof InvokeInstruction inv
                        && inv.opcode() == Opcode.INVOKESPECIAL
                        && CLS_INT_RANGE.equals(inv.owner().asInternalName())
                        && "<init>".equals(inv.name().stringValue())
                        && DESC_INT_RANGE_INIT.equals(inv.typeSymbol().descriptorString())) {
                        inRenderDistance[0] = false;
                    }
                    code.with(el);
                }));
                return;
            }
            cb.with(ce);
        });
        if (replaced[0] != 1) {
            throw new IllegalStateException(
                "Expected 1 bipush 32 for options.renderDistance in "
                    + CLS_OPTIONS + ".<init>, found " + replaced[0]);
        }
        return out;
    }
}