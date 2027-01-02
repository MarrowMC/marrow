package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.FieldSpec;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.MethodSpec;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static java.lang.classfile.ClassFile.*;
import static java.lang.classfile.Opcode.*;
import static java.lang.constant.ClassDesc.ofInternalName;
import static java.lang.constant.ConstantDescs.*;
import static java.lang.constant.MethodTypeDesc.ofDescriptor;

/** Optional server tick hooks for 26.4.1. All game types here are symbolic classfile references. */
public final class Mc264TickAccelHooks {
    public static final String STATE = "com/marrow/mc264/TickAccelState";
    public static final String RUNTIME = "com/marrow/mc264/TickAccelRuntime";
    public static final String CLS_SERVER_LEVEL = "net/minecraft/server/level/ServerLevel";
    public static final String CLS_LEVEL_TICKS = "net/minecraft/world/ticks/LevelTicks";
    public static final String CLS_LEVEL_CHUNK_TICKS = "net/minecraft/world/ticks/LevelChunkTicks";
    public static final String CLS_DISTANCE_MANAGER = "net/minecraft/server/level/DistanceManager";
    public static final String CLS_NATURAL_SPAWNER = "net/minecraft/world/level/NaturalSpawner";
    public static final String CLS_SPAWN_STATE = CLS_NATURAL_SPAWNER + "$SpawnState";
    public static final String SPAWN_STATE_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264TickAccelHooks$SpawnStateBridge";
    public static final String SIM_CHUNKS_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264TickAccelHooks$SimChunksBridge";
    public static final String SIM_CHUNKS_TARGET_INTERNAL =
        "com/marrow/hostcore/Mc264TickAccelHooks$SimChunksTarget";

    public interface SpawnStateBridge {
        Object marrow$getSpawnPredicate();
        void marrow$setSpawnPredicate(Object value);
        Object marrow$getAfterSpawnCallback();
        void marrow$setAfterSpawnCallback(Object value);
    }

    /** Exposes {@code DistanceManager.simulationChunkTracker.chunks} without reflection. */
    public interface SimChunksBridge {
        Object marrow$getSimChunks();
    }

    /** Stores the owning {@code ServerLevel}'s {@code SimulationChunkTracker.chunks} on {@code LevelTicks}. */
    public interface SimChunksTarget {
        void marrow$setSimChunks(Object chunks);
    }

    private static final Set<String> TARGETS = Set.of(CLS_SERVER_LEVEL, CLS_DISTANCE_MANAGER,
        CLS_LEVEL_TICKS, CLS_LEVEL_CHUNK_TICKS, CLS_NATURAL_SPAWNER, CLS_SPAWN_STATE);
    private static final ClassDesc GATES = ofInternalName(STATE);
    private static final ClassDesc HELPERS = ofInternalName(RUNTIME);
    private static final ClassDesc SERVER = ofInternalName(CLS_SERVER_LEVEL);
    private static final ClassDesc TICKS = ofInternalName(CLS_LEVEL_TICKS);
    private static final ClassDesc FAST_SET = ofInternalName(RUNTIME + "$TickPositionSet");
    private static final ClassDesc BRIDGE = ofInternalName(SPAWN_STATE_BRIDGE_INTERNAL);
    private static final ClassDesc SIM_BRIDGE = ofInternalName(SIM_CHUNKS_BRIDGE_INTERNAL);
    private static final ClassDesc SIM_TARGET = ofInternalName(SIM_CHUNKS_TARGET_INTERNAL);
    private static final String LEVEL = "net/minecraft/world/level/";
    private static final String CHUNK = LEVEL + "chunk/LevelChunk";
    private static final String SECTION = CHUNK + "Section";
    private static final String BLOCK = LEVEL + "block/state/BlockState";
    private static final String FLUID = LEVEL + "material/FluidState";
    private static final String POS = "net/minecraft/core/BlockPos";
    private static final String PROFILER = "net/minecraft/util/profiling/ProfilerFiller";
    private static final String RANDOM = "Lnet/minecraft/util/RandomSource;";
    private static final String TICK = "net/minecraft/world/ticks/ScheduledTick";
    private static final String QUEUE = "Ljava/util/Queue;";
    private static final String SET = "Ljava/util/Set;";
    private static final String LIST = "Ljava/util/List;";
    private static final String ORDER = "Ljava/util/Comparator;";
    private static final String STRATEGY = "Lit/unimi/dsi/fastutil/Hash$Strategy;";
    private static final String CUSTOM_SET = "it/unimi/dsi/fastutil/objects/ObjectOpenCustomHashSet";
    private static final String MAP = "it/unimi/dsi/fastutil/longs/Long2LongMap";
    private static final String ENTRY = MAP + "$Entry";
    private static final String NEXT = "nextTickForContainer";
    private static final String MIN = "marrow$minNextTick";
    private static final String VALID = "marrow$minValid";
    private static final String DEPTH = "marrow$scanDepth";
    private static final String DIRTY = "marrow$scanDirty";
    private static final String SIM_CHUNKS = "marrow$simChunks";
    private static final String SIM_TRACKER = "net/minecraft/server/level/SimulationChunkTracker";
    private static final String CHUNK_CACHE = "net/minecraft/server/level/ServerChunkCache";
    private static final String CHUNK_MAP = "net/minecraft/server/level/ChunkMap";
    private static final String CHUNK_LEVEL = "net/minecraft/server/level/ChunkLevel";
    private static final String LONG_BYTE_MAP = "Lit/unimi/dsi/fastutil/longs/Long2ByteMap;";
    private static final String LONG_OBJ_MAP = "Lit/unimi/dsi/fastutil/longs/Long2ObjectMap;";
    private static final String LONG_PRED = "Ljava/util/function/LongPredicate;";
    private static final String PROBE = "(L" + POS + ";Ljava/lang/Object;)Z";
    private static final String CAN_SPAWN = "(Lnet/minecraft/world/entity/EntityType;L" + LEVEL
        + "Level;L" + POS + ";L" + LEVEL + "chunk/ChunkAccess;)Z";
    private static final String AFTER_SPAWN = "(Lnet/minecraft/world/entity/Mob;L" + LEVEL + "chunk/ChunkAccess;)V";
    private static final String LOCAL_CAP = "(Lnet/minecraft/world/entity/MobCategory;L" + LEVEL + "ChunkPos;)Z";
    private static final int PRIVATE_FIELD = ACC_PRIVATE | ACC_SYNTHETIC;

    private Mc264TickAccelHooks() {}

    public static Set<String> targetClasses(boolean dedicatedServer) { return TARGETS; }

    public static boolean isTargetClass(String name, boolean dedicatedServer) {
        return name != null && TARGETS.contains(name);
    }

    /** Check all anchors before applying any edits. A rejected set leaves earlier patches intact. */
    public static byte[] patchClass(String name, byte[] bytes, boolean dedicatedServer,
                                    ClassHierarchyResolver resolver) {
        if (bytes == null || !isTargetClass(name, dedicatedServer)) return null;
        try {
            var effective = resolver != null ? resolver : ClassFileHooker.offlineResolver(null);
            var cf = ClassFile.of(ClassHierarchyResolverOption.of(effective));
            ClassModel model = cf.parse(bytes);
            if (!model.thisClass().asInternalName().equals(name) || alreadyPatched(model)) return null;
            var edits = new HashMap<MethodModel, CodeTransform>();
            List<FieldSpec> fields = new ArrayList<>();
            List<MethodSpec> methods = new ArrayList<>();
            List<Hook> hooks = new ArrayList<>();
            List<String> interfaces = new ArrayList<>();
            switch (name) {
                case CLS_SERVER_LEVEL -> {
                    samplePositions(model, edits);
                    bindServerLevelSimChunks(model, edits);
                }
                case CLS_DISTANCE_MANAGER -> {
                    distanceManagerBridge(model, methods);
                    interfaces.add(SIM_CHUNKS_BRIDGE_INTERNAL);
                }
                case CLS_LEVEL_TICKS, CLS_LEVEL_CHUNK_TICKS -> {
                    boolean level = name.equals(CLS_LEVEL_TICKS);
                    constructor(model, edits, level, level ? "(Ljava/util/function/LongPredicate;)V" : "()V");
                    probe(model, edits, level);
                    if (level) {
                        deadlines(model, edits, fields, methods);
                        interfaces.add(SIM_CHUNKS_TARGET_INTERNAL);
                    } else {
                        constructor(model, edits, false, "(" + LIST + ")V");
                        smallPack(model, hooks);
                    }
                }
                case CLS_NATURAL_SPAWNER -> spawnCallbacks(model, edits);
                case CLS_SPAWN_STATE -> {
                    spawnFields(model, fields, methods);
                    interfaces.add(SPAWN_STATE_BRIDGE_INTERNAL);
                }
                default -> { return null; }
            }
            byte[] out = edits.isEmpty() ? bytes : cf.transformClass(model, (cb, element) -> {
                if (element instanceof MethodModel m && edits.containsKey(m)) {
                    cb.transformMethod(m, MethodTransform.transformingCode(edits.get(m)));
                } else cb.with(element);
            });
            if (!hooks.isEmpty() || !fields.isEmpty() || !interfaces.isEmpty() || !methods.isEmpty()) {
                out = ClassFileHooker.apply(out, hooks, fields, interfaces, methods, effective);
            }
            // The classfile builder regenerates frames for changed code. Whole-class verification
            // also needs dependencies of untouched vanilla methods, unavailable to jar-only callers.
            return out;
        } catch (RuntimeException | ClassFormatError | VerifyError mismatch) {
            return null;
        }
    }

    private static boolean alreadyPatched(ClassModel model) {
        if (model.interfaces().stream().anyMatch(i -> {
            ClassDesc sym = i.asSymbol();
            return sym.equals(BRIDGE) || sym.equals(SIM_BRIDGE) || sym.equals(SIM_TARGET);
        })) return true;
        for (var field : model.fields()) {
            String name = field.fieldName().stringValue();
            if (switch (name) {
                case MIN, VALID, DEPTH, DIRTY, SIM_CHUNKS, "marrow$spawnPredicate", "marrow$afterSpawnCallback" -> true;
                default -> false;
            }) return true;
        }
        for (var method : model.methods()) {
            if (method.code().isEmpty()) continue;
            for (var e : method.code().get()) {
                if (e instanceof InvokeInstruction i
                    && (i.owner().asSymbol().equals(GATES) || i.owner().asSymbol().equals(HELPERS))) return true;
            }
        }
        return false;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Unexpected 26.4.1 tick anchor");
    }

    private static void field(ClassModel model, String name, String desc) {
        require(model.fields().stream().anyMatch(f -> f.fieldName().equalsString(name)
            && f.fieldType().equalsString(desc) && (f.flags().flagsMask() & ACC_STATIC) == 0));
    }

    /** Index by instruction, independent of constant pool indices, debug attributes and byte offsets. */
    static final class Code {
        final MethodModel method;
        final List<Instruction> insns = new ArrayList<>();
        final Map<Label, Integer> labels = new HashMap<>();
        int index;

        Code(ClassModel model, String name, String desc) {
            this(model, name, desc, false);
        }

        Code(ClassModel model, String name, String desc, boolean isStatic) {
            method = model.methods().stream()
                .filter(m -> m.methodName().equalsString(name) && m.methodType().equalsString(desc))
                .findFirst().orElseThrow();
            require(((method.flags().flagsMask() & ACC_STATIC) != 0) == isStatic);
            var code = method.code().orElseThrow();
            require(code.exceptionHandlers().isEmpty());
            for (CodeElement e : code) {
                if (e instanceof Instruction i) insns.add(i);
                else if (e instanceof LabelTarget t) labels.put(t.label(), insns.size());
            }
        }

        int unique(Predicate<Instruction> match) {
            int found = -1;
            for (int i = 0; i < insns.size(); i++) {
                if (match.test(insns.get(i))) {
                    require(found < 0);
                    found = i;
                }
            }
            require(found >= 0);
            return found;
        }

        Code at(int n) { index = n; return this; }
        Instruction next() { return insns.get(index++); }
        Code op(Opcode op) { require(next().opcode() == op); return this; }
        Code constant(Object value) {
            require(next() instanceof ConstantInstruction c && value.equals(c.constantValue()));
            return this;
        }
        Code local(Opcode op, int slot) {
            Instruction i = next();
            require(i.opcode() == op && (i instanceof LoadInstruction l && l.slot() == slot
                || i instanceof StoreInstruction s && s.slot() == slot));
            return this;
        }
        Code field(Opcode op, String owner, String name, String desc) {
            require(next() instanceof FieldInstruction f && f.opcode() == op
                && f.owner().asInternalName().equals(owner) && f.name().equalsString(name)
                && f.type().equalsString(desc));
            return this;
        }
        Code call(Opcode op, String owner, String name, String desc) {
            require(next() instanceof InvokeInstruction i && i.opcode() == op
                && i.owner().asInternalName().equals(owner) && i.name().equalsString(name)
                && i.type().equalsString(desc));
            return this;
        }
        Code cast(String name) {
            require(next() instanceof TypeCheckInstruction i && i.opcode() == CHECKCAST
                && i.type().asInternalName().equals(name));
            return this;
        }
        int branch(Opcode op) {
            var b = (BranchInstruction) next();
            require(b.opcode() == op);
            return labels.get(b.target());
        }
        void end() { require(index == insns.size()); }
    }

    private abstract static class IndexedTransform implements CodeTransform {
        private int index;

        @Override
        public final void accept(CodeBuilder cb, CodeElement e) {
            if (e instanceof Instruction i) emit(cb, i, index++);
            else cb.with(e);
        }

        abstract void emit(CodeBuilder cb, Instruction i, int index);
    }

    private static void count(CodeBuilder cb, String counter) {
        ClassDesc adder = ofInternalName("java/util/concurrent/atomic/LongAdder");
        cb.getstatic(GATES, "STATS", CD_boolean).ifThen(b ->
            b.getstatic(GATES, counter, adder).invokevirtual(adder, "increment", MTD_void));
    }

    private static void samplePositions(ClassModel model, Map<MethodModel, CodeTransform> edits) {
        require(model.superclass().orElseThrow().asInternalName().equals(LEVEL + "Level"));
        require(model.methods().stream().noneMatch(m -> m.methodName().equalsString("getBlockRandomPos")));
        require(model.fields().stream().noneMatch(f -> f.fieldName().equalsString("randValue")));
        Code c = new Code(model, "tickChunk", "(L" + CHUNK + ";I)V");
        String sample = "(IIII)L" + POS + ";";
        String randomTick = "(L" + CLS_SERVER_LEVEL + ";L" + POS + ";" + RANDOM + ")V";
        String chunkPos = LEVEL + "ChunkPos";
        c.op(ALOAD_1).call(INVOKEVIRTUAL, CHUNK, "getPos", "()L" + chunkPos + ";").op(ASTORE_3)
            .op(ALOAD_3).call(INVOKEVIRTUAL, chunkPos, "getMinBlockX", "()I").local(ISTORE, 4)
            .op(ALOAD_3).call(INVOKEVIRTUAL, chunkPos, "getMinBlockZ", "()I").local(ISTORE, 5);
        require(c.insns.stream().filter(i -> i instanceof InvokeInstruction inv
            && (inv.name().equalsString("randomTick") || inv.name().equalsString("onBlockRandomTick"))).count() == 2);
        int precipitation = c.unique(i -> i instanceof InvokeInstruction inv && inv.name().equalsString("tickPrecipitation"));
        c.at(precipitation - 6).op(ALOAD_0).local(ILOAD, 4).op(ICONST_0).local(ILOAD, 5).constant(15)
            .call(INVOKEVIRTUAL, CLS_SERVER_LEVEL, "getBlockRandomPos", sample)
            .call(INVOKEVIRTUAL, CLS_SERVER_LEVEL, "tickPrecipitation", "(L" + POS + ";)V");
        require(c.insns.stream().filter(i -> i instanceof InvokeInstruction inv
            && inv.name().equalsString("getBlockRandomPos")).count() == 2);
        int tickBlocks = c.unique(i -> i instanceof ConstantInstruction k && "tickBlocks".equals(k.constantValue()));
        require(tickBlocks > precipitation);
        int lookup = c.unique(i -> i instanceof InvokeInstruction inv && inv.name().equalsString("getBlockState"));
        int y = c.unique(i -> i instanceof InvokeInstruction inv && inv.name().equalsString("sectionToBlockCoord"));
        require(y > tickBlocks);
        c.at(y - 1).local(ILOAD, 10).call(INVOKESTATIC, "net/minecraft/core/SectionPos", "sectionToBlockCoord", "(I)I")
            .local(ISTORE, 11).op(ICONST_0).local(ISTORE, 12).local(ILOAD, 12).op(ILOAD_2).op(IF_ICMPGE);
        int start = c.index;
        c.op(ALOAD_0).local(ILOAD, 4).local(ILOAD, 11).local(ILOAD, 5).constant(15)
            .call(INVOKEVIRTUAL, CLS_SERVER_LEVEL, "getBlockRandomPos", sample);
        int store = c.index;
        c.local(ASTORE, 13).local(ALOAD, 6).constant("randomTick")
            .call(INVOKEINTERFACE, PROFILER, "push", "(Ljava/lang/String;)V");
        int coords = c.index;
        c.local(ALOAD, 9);
        int axis = 0;
        for (int base : new int[] {4, 11, 5}) {
            c.local(ALOAD, 13).call(INVOKEVIRTUAL, POS, "get" + "XYZ".charAt(axis++), "()I")
                .local(ILOAD, base).op(ISUB);
        }
        require(c.index == lookup);
        c.call(INVOKEVIRTUAL, SECTION, "getBlockState", "(III)L" + BLOCK + ";").local(ASTORE, 14);
        c.local(ALOAD, 14).call(INVOKEVIRTUAL, BLOCK, "isRandomlyTicking", "()Z");
        int fluid = c.branch(IFEQ);
        c.local(ALOAD, 14).op(ALOAD_0);
        int blockPos = c.index;
        c.local(ALOAD, 13).op(ALOAD_0).field(GETFIELD, CLS_SERVER_LEVEL, "random", RANDOM);
        if (c.insns.get(c.index).opcode() == INVOKESTATIC) {
            c.call(INVOKESTATIC, Mc264Hooks.SERVER_POLICY, "onBlockRandomTick", "(L" + BLOCK + ";" + randomTick.substring(1));
        } else {
            c.call(INVOKEVIRTUAL, BLOCK, "randomTick", randomTick);
        }
        require(c.index == fluid);
        c.local(ALOAD, 14).call(INVOKEVIRTUAL, BLOCK, "getFluidState", "()L" + FLUID + ";")
            .local(ASTORE, 15).local(ALOAD, 15).call(INVOKEVIRTUAL, FLUID, "isRandomlyTicking", "()Z");
        int pop = c.branch(IFEQ);
        c.local(ALOAD, 15).op(ALOAD_0);
        int fluidPos = c.index;
        c.local(ALOAD, 13).op(ALOAD_0).field(GETFIELD, CLS_SERVER_LEVEL, "random", RANDOM)
            .call(INVOKEVIRTUAL, FLUID, "randomTick", randomTick);
        require(c.index == pop);
        c.local(ALOAD, 6).call(INVOKEINTERFACE, PROFILER, "pop", "()V").op(IINC).op(GOTO)
            .op(IINC).op(GOTO).local(ALOAD, 6).call(INVOKEINTERFACE, PROFILER, "pop", "()V").op(RETURN).end();

        // Both paths converge at the original profiler push, state read and callback sites.
        edits.put(c.method, new IndexedTransform() {
            int fast, x, yOffset, z;
            Label sampled, read;

            @Override
            public void atStart(CodeBuilder b) {
                fast = b.allocateLocal(TypeKind.INT);
                x = b.allocateLocal(TypeKind.INT);
                yOffset = b.allocateLocal(TypeKind.INT);
                z = b.allocateLocal(TypeKind.INT);
                Label vanilla = b.newLabel();
                Label initDone = b.newLabel();
                b.invokestatic(GATES, "isPosEnabled", ofDescriptor("()Z")).ifeq(vanilla)
                    .aload(0).invokevirtual(CD_Object, "getClass", ofDescriptor("()Ljava/lang/Class;"))
                    .ldc(SERVER).if_acmpne(vanilla)
                    .iconst_1().istore(fast).goto_(initDone)
                    .labelBinding(vanilla).iconst_0().istore(fast)
                    .labelBinding(initDone)
                    .iconst_0().istore(x).iconst_0().istore(yOffset).iconst_0().istore(z);
            }

            @Override
            void emit(CodeBuilder b, Instruction i, int n) {
                if (n == start) {
                    Label vanilla = b.newLabel();
                    sampled = b.newLabel();
                    read = b.newLabel();
                    b.iload(fast).ifeq(vanilla)
                        .aload(0).dup().getfield(SERVER, "randValue", CD_int)
                        .iconst_3().imul().ldc(1013904223).iadd().dup_x1().putfield(SERVER, "randValue", CD_int)
                        .iconst_2().ishr().dup().bipush(15).iand().istore(x)
                        .dup().bipush(16).ishr().bipush(15).iand().istore(yOffset)
                        .bipush(8).ishr().bipush(15).iand().istore(z);
                    count(b, "posSamples");
                    b.aconst_null().goto_(sampled).labelBinding(vanilla);
                } else if (n == store) {
                    b.labelBinding(sampled);
                } else if (n == coords) {
                    Label vanilla = b.newLabel();
                    b.iload(fast).ifeq(vanilla).aload(9).iload(x).iload(yOffset).iload(z)
                        .goto_(read).labelBinding(vanilla);
                } else if (n == lookup) {
                    b.labelBinding(read);
                } else if (n == blockPos || n == fluidPos) {
                    // A successful vanilla getX already implies a non-null position.
                    ClassDesc pos = ofInternalName(POS);
                    b.aload(13).ifThen(IFNULL, make -> {
                        make.new_(pos).dup().iload(4).iload(x).iadd().iload(11).iload(yOffset).iadd()
                            .iload(5).iload(z).iadd().invokespecial(pos, "<init>", ofDescriptor("(III)V")).astore(13);
                        count(make, "posMaterialized");
                    });
                }
                b.with(i);
            }
        });
    }

    private static void constructor(ClassModel model, Map<MethodModel, CodeTransform> edits,
                                    boolean level, String desc) {
        require(model.methods().stream().filter(m -> m.methodName().equalsString("<init>")).count() == (level ? 1 : 2));
        Code c = new Code(model, "<init>", desc);
        String owner = model.thisClass().asInternalName();
        String setName = level ? "toRunThisTickSet" : "ticksPerPosition";
        field(model, setName, SET);
        int set = c.unique(i -> i instanceof NewObjectInstruction n && n.className().asInternalName().equals(CUSTOM_SET));
        c.at(set - 1).op(ALOAD_0).op(NEW).op(DUP).field(GETSTATIC, TICK, "UNIQUE_TICK_HASH", STRATEGY)
            .call(INVOKESPECIAL, CUSTOM_SET, "<init>", "(" + STRATEGY + ")V").field(PUTFIELD, owner, setName, SET);
        edits.put(c.method, new IndexedTransform() {
            @Override
            void emit(CodeBuilder b, Instruction i, int n) {
                if (n == set || n == set + 1) return;
                if (n == set + 3) {
                    b.invokestatic(HELPERS, "newTickPositionSet", ofDescriptor("(" + STRATEGY + ")" + SET));
                } else b.with(i);
            }
        });
    }

    private static void probe(ClassModel model, Map<MethodModel, CodeTransform> edits, boolean level) {
        String owner = model.thisClass().asInternalName();
        String set = level ? "toRunThisTickSet" : "ticksPerPosition";
        Code c = new Code(model, level ? "willTickThisTick" : "hasScheduledTick", PROBE);
        if (level) {
            field(model, "toRunThisTick", QUEUE);
            c.op(ALOAD_0).call(INVOKEVIRTUAL, owner, "calculateTickSetIfNeeded", "()V");
            Code calc = new Code(model, "calculateTickSetIfNeeded", "()V");
            calc.op(ALOAD_0).field(GETFIELD, owner, set, SET).call(INVOKEINTERFACE, "java/util/Set", "isEmpty", "()Z");
            int end = calc.branch(IFEQ);
            calc.op(ALOAD_0).field(GETFIELD, owner, "toRunThisTick", QUEUE)
                .call(INVOKEINTERFACE, "java/util/Queue", "isEmpty", "()Z");
            require(calc.branch(IFNE) == end);
            calc.op(ALOAD_0).field(GETFIELD, owner, set, SET).op(ALOAD_0).field(GETFIELD, owner, "toRunThisTick", QUEUE)
                .call(INVOKEINTERFACE, "java/util/Set", "addAll", "(Ljava/util/Collection;)Z").op(POP);
            require(calc.index == end);
            calc.op(RETURN).end();
        }
        c.op(ALOAD_0).field(GETFIELD, owner, set, SET).op(ALOAD_2).op(ALOAD_1)
            .call(INVOKESTATIC, TICK, "probe", "(Ljava/lang/Object;L" + POS + ";)L" + TICK + ";")
            .call(INVOKEINTERFACE, "java/util/Set", "contains", "(Ljava/lang/Object;)Z").op(IRETURN).end();
        edits.put(c.method, new CodeTransform() {
            @Override
            public void atStart(CodeBuilder b) {
                Label vanilla = b.newLabel();
                ClassDesc setType = ClassDesc.ofDescriptor(SET);
                ClassDesc self = ofInternalName(owner);
                b.invokestatic(GATES, "isProbeEnabled", ofDescriptor("()Z")).ifeq(vanilla);
                b.aload(0).getfield(self, set, setType).instanceOf(FAST_SET).ifeq(vanilla);
                if (level) b.aload(0).invokevirtual(self, "calculateTickSetIfNeeded", MTD_void);
                b.aload(0).getfield(self, set, setType).checkcast(FAST_SET).aload(1).aload(2)
                    .invokevirtual(FAST_SET, "containsPosType", ofDescriptor(PROBE)).ireturn().labelBinding(vanilla);
            }

            @Override
            public void accept(CodeBuilder b, CodeElement e) { b.with(e); }
        });
    }

    private static void smallPack(ClassModel model, List<Hook> hooks) {
        field(model, "tickQueue", QUEUE);
        field(model, "pendingTicks", LIST);
        Code c = new Code(model, "pack", "(J)" + LIST);
        c.op(NEW).op(DUP).op(ALOAD_0).field(GETFIELD, CLS_LEVEL_CHUNK_TICKS, "tickQueue", QUEUE)
            .call(INVOKEINTERFACE, "java/util/Queue", "size", "()I")
            .call(INVOKESPECIAL, "java/util/ArrayList", "<init>", "(I)V").op(ASTORE_3)
            .op(ALOAD_0).field(GETFIELD, CLS_LEVEL_CHUNK_TICKS, "pendingTicks", LIST);
        int live = c.branch(IFNULL);
        c.op(ALOAD_3).op(ALOAD_0).field(GETFIELD, CLS_LEVEL_CHUNK_TICKS, "pendingTicks", LIST)
            .call(INVOKEINTERFACE, "java/util/List", "addAll", "(Ljava/util/Collection;)Z").op(POP);
        require(c.index == live);
        c.op(NEW).op(DUP).op(ALOAD_0).field(GETFIELD, CLS_LEVEL_CHUNK_TICKS, "tickQueue", QUEUE)
            .call(INVOKESPECIAL, "java/util/ArrayList", "<init>", "(Ljava/util/Collection;)V")
            .local(ASTORE, 4).local(ALOAD, 4).field(GETSTATIC, CLS_LEVEL_CHUNK_TICKS, "SUB_TICK_ORDERING", ORDER)
            .call(INVOKEINTERFACE, "java/util/List", "sort", "(" + ORDER + ")V")
            .local(ALOAD, 4).call(INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;")
            .local(ASTORE, 5);
        int loop = c.index;
        c.local(ALOAD, 5).call(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z");
        int end = c.branch(IFEQ);
        c.local(ALOAD, 5).call(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;")
            .cast(TICK).local(ASTORE, 6).op(ALOAD_3).local(ALOAD, 6).op(LLOAD_1)
            .call(INVOKEVIRTUAL, TICK, "toSavedTick", "(J)Lnet/minecraft/world/ticks/SavedTick;")
            .call(INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z").op(POP);
        require(c.branch(GOTO) == loop && c.index == end);
        c.op(ALOAD_3).op(ARETURN).end();
        hooks.add(Hook.headOverrideRef("pack", "(J)" + LIST, RUNTIME, "tryPackSmall", "(" + QUEUE + LIST + "J)" + LIST,
            Arg.field(CLS_LEVEL_CHUNK_TICKS, "tickQueue", QUEUE),
            Arg.field(CLS_LEVEL_CHUNK_TICKS, "pendingTicks", LIST), Arg.lload(1)));
    }

    private static void verifyMap(ClassModel model) {
        String concrete = "it/unimi/dsi/fastutil/longs/Long2LongOpenHashMap";
        String configure = "(L" + concrete + ";)V";
        Code init = new Code(model, "<init>", "(Ljava/util/function/LongPredicate;)V");
        int store = init.unique(i -> i instanceof FieldInstruction f && f.name().equalsString(NEXT));
        init.at(store - 7).op(ALOAD_0);
        require(init.next() instanceof NewObjectInstruction n && n.className().asInternalName().equals(concrete));
        init.op(DUP).call(INVOKESPECIAL, concrete, "<init>", "()V");
        var configureMap = (InvokeDynamicInstruction) init.next();
        require(configureMap.name().equalsString("accept") && configureMap.type().equalsString("()Ljava/util/function/Consumer;"));
        checkLambda(configureMap, 6, CLS_LEVEL_TICKS, "lambda$new$0", configure);
        init.call(INVOKESTATIC, "net/minecraft/util/Util", "make",
            "(Ljava/lang/Object;Ljava/util/function/Consumer;)Ljava/lang/Object;")
            .cast(MAP).field(PUTFIELD, CLS_LEVEL_TICKS, NEXT, "L" + MAP + ";");
        new Code(model, "lambda$new$0", configure, true).op(ALOAD_0).constant(Long.MAX_VALUE)
            .call(INVOKEVIRTUAL, concrete, "defaultReturnValue", "(J)V").op(RETURN).end();
    }

    private static void distanceManagerBridge(ClassModel model, List<MethodSpec> methods) {
        String trackerDesc = "L" + SIM_TRACKER + ";";
        field(model, "simulationChunkTracker", trackerDesc);
        new Code(model, "inBlockTickingRange", "(J)Z")
            .op(ALOAD_0).field(GETFIELD, CLS_DISTANCE_MANAGER, "simulationChunkTracker", trackerDesc)
            .op(LLOAD_1).call(INVOKEVIRTUAL, SIM_TRACKER, "getLevel", "(J)I")
            .call(INVOKESTATIC, CHUNK_LEVEL, "isBlockTicking", "(I)Z")
            .op(IRETURN).end();
        require(model.methods().stream().noneMatch(m -> m.methodName().equalsString("marrow$getSimChunks")));
        ClassDesc owner = ofInternalName(CLS_DISTANCE_MANAGER);
        ClassDesc tracker = ofInternalName(SIM_TRACKER);
        ClassDesc mapDesc = ClassDesc.ofDescriptor(LONG_BYTE_MAP);
        methods.add(new MethodSpec(ACC_PUBLIC | ACC_SYNTHETIC, "marrow$getSimChunks", "()Ljava/lang/Object;", b -> {
            Label missing = b.newLabel();
            b.aload(0).getfield(owner, "simulationChunkTracker", tracker).dup().ifnull(missing)
                .getfield(tracker, "chunks", mapDesc).areturn()
                .labelBinding(missing).pop().aconst_null().areturn();
        }));
    }

    private static void bindServerLevelSimChunks(ClassModel model, Map<MethodModel, CodeTransform> edits) {
        String ticksDesc = "L" + CLS_LEVEL_TICKS + ";";
        String cacheDesc = "L" + CHUNK_CACHE + ";";
        field(model, "blockTicks", ticksDesc);
        field(model, "fluidTicks", ticksDesc);
        field(model, "chunkSource", cacheDesc);

        // Pin both predicates so simChunks stays a strict superset of tickCheck.
        Code ticking = new Code(model, "isPositionTickingWithEntitiesLoaded", "(J)Z");
        ticking.op(ALOAD_0).op(LLOAD_1).call(INVOKEVIRTUAL, CLS_SERVER_LEVEL, "areEntitiesLoaded", "(J)Z");
        int fail = ticking.branch(IFEQ);
        ticking.op(ALOAD_0).field(GETFIELD, CLS_SERVER_LEVEL, "chunkSource", cacheDesc)
            .op(LLOAD_1).call(INVOKEVIRTUAL, CHUNK_CACHE, "isPositionTicking", "(J)Z");
        require(ticking.branch(IFEQ) == fail);
        ticking.constant(1);
        int ret = ticking.branch(GOTO);
        require(ticking.index == fail);
        ticking.constant(0);
        require(ticking.index == ret);
        ticking.op(IRETURN).end();

        new Code(model, "shouldTickBlocksAt", "(J)Z")
            .op(ALOAD_0).field(GETFIELD, CLS_SERVER_LEVEL, "chunkSource", cacheDesc)
            .field(GETFIELD, CHUNK_CACHE, "chunkMap", "L" + CHUNK_MAP + ";")
            .call(INVOKEVIRTUAL, CHUNK_MAP, "getDistanceManager", "()L" + CLS_DISTANCE_MANAGER + ";")
            .op(LLOAD_1).call(INVOKEVIRTUAL, CLS_DISTANCE_MANAGER, "inBlockTickingRange", "(J)Z")
            .op(IRETURN).end();

        List<MethodModel> ctors = model.methods().stream()
            .filter(m -> m.methodName().equalsString("<init>")).toList();
        require(ctors.size() == 1);
        Code init = new Code(model, "<init>", ctors.getFirst().methodType().stringValue());
        int blockPut = init.unique(i -> i instanceof FieldInstruction f
            && f.opcode() == PUTFIELD && f.name().equalsString("blockTicks"));
        int fluidPut = init.unique(i -> i instanceof FieldInstruction f
            && f.opcode() == PUTFIELD && f.name().equalsString("fluidTicks"));
        int cachePut = init.unique(i -> i instanceof FieldInstruction f
            && f.opcode() == PUTFIELD && f.name().equalsString("chunkSource"));
        require(blockPut < cachePut && fluidPut < cachePut);
        for (int put : new int[] {blockPut, fluidPut}) {
            init.at(put - 6).op(ALOAD_0);
            require(init.next() instanceof NewObjectInstruction n && n.className().asInternalName().equals(CLS_LEVEL_TICKS));
            init.op(DUP).op(ALOAD_0);
            var indy = (InvokeDynamicInstruction) init.next();
            require(indy.name().equalsString("test")
                && indy.type().equalsString("(L" + CLS_SERVER_LEVEL + ";)" + LONG_PRED));
            checkLambda(indy, 5, CLS_SERVER_LEVEL, "isPositionTickingWithEntitiesLoaded", "(J)Z");
            init.call(INVOKESPECIAL, CLS_LEVEL_TICKS, "<init>", "(" + LONG_PRED + ")V");
        }
        ClassDesc ticksType = ClassDesc.ofDescriptor(ticksDesc);
        ClassDesc cacheType = ClassDesc.ofDescriptor(cacheDesc);
        MethodTypeDesc bindDesc = ofDescriptor(
            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V");
        edits.put(init.method, new IndexedTransform() {
            @Override
            void emit(CodeBuilder b, Instruction i, int n) {
                b.with(i);
                if (n == cachePut) {
                    b.aload(0)
                        .aload(0).getfield(SERVER, "blockTicks", ticksType)
                        .aload(0).getfield(SERVER, "fluidTicks", ticksType)
                        .aload(0).getfield(SERVER, "chunkSource", cacheType)
                        .invokestatic(HELPERS, "bindSimChunks", bindDesc);
                }
            }
        });
    }

    private static void deadlines(ClassModel model, Map<MethodModel, CodeTransform> edits,
                                  List<FieldSpec> fields, List<MethodSpec> methods) {
        verifyMap(model);
        field(model, "allContainers", LONG_OBJ_MAP);
        field(model, "tickCheck", LONG_PRED);
        field(model, "containersToTick", QUEUE);
        String mapType = "L" + MAP + ";";
        field(model, NEXT, mapType);
        // Account for every map reference. Five reads feed two puts, two removals and one iterator.
        int reads = 0, writes = 0, puts = 0, repairs = 0;
        for (MethodModel m : model.methods()) {
            for (CodeElement e : m.code().orElseThrow()) {
                if (e instanceof FieldInstruction f && f.name().equalsString(NEXT)) {
                    require(f.owner().asSymbol().equals(TICKS) && f.type().equalsString(mapType));
                    if (f.opcode() == GETFIELD) reads++;
                    else {
                        require(f.opcode() == PUTFIELD && m.methodName().equalsString("<init>"));
                        writes++;
                    }
                }
                if (e instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    if (owner.equals(MAP)) {
                        require(inv.opcode() == INVOKEINTERFACE);
                        if (inv.name().equalsString("put") && inv.type().equalsString("(JJ)J")) puts++;
                        else require(inv.name().equalsString("remove") && inv.type().equalsString("(J)J"));
                    } else if (owner.equals(ENTRY)) {
                        if (inv.name().equalsString("setValue") && inv.type().equalsString("(J)J")) repairs++;
                        else require(inv.name().equalsString("getLongKey") || inv.name().equalsString("getLongValue"));
                    }
                }
            }
        }
        require(reads == 5 && writes == 1 && puts == 2 && repairs == 1);
        String chunkPos = LEVEL + "ChunkPos";
        Code add = mapAccess(model, "addContainer", "(L" + chunkPos + ";L" + CLS_LEVEL_CHUNK_TICKS + ";)V");
        add.op(LLOAD_3).local(ALOAD, 5);
        invalidate(add, edits);
        Code update = mapAccess(model, "updateContainerScheduling", "(L" + TICK + ";)V");
        update.op(ALOAD_1).call(INVOKEVIRTUAL, TICK, "pos", "()L" + POS + ";")
            .call(INVOKESTATIC, chunkPos, "pack", "(L" + POS + ";)J").op(ALOAD_1);
        invalidate(update, edits);
        mapAccess(model, "removeContainer", "(L" + chunkPos + ";)V")
            .op(LLOAD_2).call(INVOKEINTERFACE, MAP, "remove", "(J)J").op(POP2);
        mapAccess(model, "lambda$clearArea$1", "(Ljava/util/function/Predicate;JL" + CLS_LEVEL_CHUNK_TICKS + ";)V")
            .op(LLOAD_2).call(INVOKEINTERFACE, MAP, "remove", "(J)J").op(POP2);
        Code scan = mapAccess(model, "sortContainersToTick", "(J)V");
        int value = verifyScan(scan);
        edits.put(scan.method, new ScanTransform(value));
        fields.add(new FieldSpec(PRIVATE_FIELD, MIN, "J"));
        fields.add(new FieldSpec(PRIVATE_FIELD, VALID, "Z"));
        fields.add(new FieldSpec(PRIVATE_FIELD, DEPTH, "I"));
        fields.add(new FieldSpec(PRIVATE_FIELD, DIRTY, "Z"));
        fields.add(new FieldSpec(PRIVATE_FIELD, SIM_CHUNKS, "Ljava/lang/Object;"));
        require(model.methods().stream().noneMatch(m -> m.methodName().equalsString("marrow$setSimChunks")));
        methods.add(new MethodSpec(ACC_PUBLIC | ACC_SYNTHETIC, "marrow$setSimChunks", "(Ljava/lang/Object;)V",
            b -> b.aload(0).aload(1).putfield(TICKS, SIM_CHUNKS, CD_Object).return_()));
    }

    private static Code mapAccess(ClassModel model, String method, String desc) {
        Code c = new Code(model, method, desc);
        int read = c.unique(i -> i instanceof FieldInstruction f && f.name().equalsString(NEXT));
        return c.at(read - 1).op(ALOAD_0).field(GETFIELD, CLS_LEVEL_TICKS, NEXT, "L" + MAP + ";");
    }

    private static void invalidate(Code c, Map<MethodModel, CodeTransform> edits) {
        c.call(INVOKEVIRTUAL, TICK, "triggerTick", "()J");
        int put = c.index;
        c.call(INVOKEINTERFACE, MAP, "put", "(JJ)J").op(POP2);
        edits.put(c.method, new IndexedTransform() {
            @Override
            void emit(CodeBuilder b, Instruction i, int n) {
                // Even a disabled writer must invalidate an earlier floor or a scan in progress.
                if (n == put) {
                    Label invalidate = b.newLabel(), done = b.newLabel();
                    b.aload(0).getfield(TICKS, VALID, CD_boolean).ifne(invalidate)
                        .aload(0).getfield(TICKS, DEPTH, CD_int).ifeq(done)
                        .labelBinding(invalidate).aload(0).iconst_0().putfield(TICKS, VALID, CD_boolean)
                        .aload(0).iconst_1().putfield(TICKS, DIRTY, CD_boolean).labelBinding(done);
                }
                b.with(i);
            }
        });
    }

    // A removal cannot lower the minimum. The sole in-place repair is safe only if it raises
    // a due deadline above gameTime. Check both signed comparisons and their destinations.
    private static int verifyScan(Code c) {
        String iterator = "it/unimi/dsi/fastutil/objects/ObjectIterator";
        String containers = "it/unimi/dsi/fastutil/longs/Long2ObjectMap";
        require(c.index == 2);
        c.call(INVOKESTATIC, MAP + "s", "fastIterator", "(L" + MAP + ";)L" + iterator + ";").op(ASTORE_3);
        int loop = c.index;
        c.op(ALOAD_3).call(INVOKEINTERFACE, iterator, "hasNext", "()Z");
        int exit = c.branch(IFEQ);
        c.op(ALOAD_3).call(INVOKEINTERFACE, iterator, "next", "()Ljava/lang/Object;").cast(ENTRY)
            .local(ASTORE, 4).local(ALOAD, 4).call(INVOKEINTERFACE, ENTRY, "getLongKey", "()J")
            .local(LSTORE, 5).local(ALOAD, 4);
        int value = c.index;
        c.call(INVOKEINTERFACE, ENTRY, "getLongValue", "()J").local(LSTORE, 7).local(LLOAD, 7).op(LLOAD_1).op(LCMP);
        int next = c.branch(IFGT);
        c.op(ALOAD_0).field(GETFIELD, CLS_LEVEL_TICKS, "allContainers", "L" + containers + ";")
            .local(LLOAD, 5).call(INVOKEINTERFACE, containers, "get", "(J)Ljava/lang/Object;")
            .cast(CLS_LEVEL_CHUNK_TICKS).local(ASTORE, 9).local(ALOAD, 9);
        int peek = c.branch(IFNONNULL);
        c.op(ALOAD_3).call(INVOKEINTERFACE, iterator, "remove", "()V");
        require(c.branch(GOTO) == next && c.index == peek);
        c.local(ALOAD, 9).call(INVOKEVIRTUAL, CLS_LEVEL_CHUNK_TICKS, "peek", "()L" + TICK + ";")
            .local(ASTORE, 10).local(ALOAD, 10);
        int checkTime = c.branch(IFNONNULL);
        c.op(ALOAD_3).call(INVOKEINTERFACE, iterator, "remove", "()V");
        require(c.branch(GOTO) == next && c.index == checkTime);
        c.local(ALOAD, 10).call(INVOKEVIRTUAL, TICK, "triggerTick", "()J").op(LLOAD_1).op(LCMP);
        int checkChunk = c.branch(IFLE);
        c.local(ALOAD, 4).local(ALOAD, 10).call(INVOKEVIRTUAL, TICK, "triggerTick", "()J")
            .call(INVOKEINTERFACE, ENTRY, "setValue", "(J)J").op(POP2);
        require(c.branch(GOTO) == next && c.index == checkChunk);
        c.op(ALOAD_0).field(GETFIELD, CLS_LEVEL_TICKS, "tickCheck", "Ljava/util/function/LongPredicate;")
            .local(LLOAD, 5).call(INVOKEINTERFACE, "java/util/function/LongPredicate", "test", "(J)Z");
        require(c.branch(IFEQ) == next);
        c.op(ALOAD_3).call(INVOKEINTERFACE, iterator, "remove", "()V")
            .op(ALOAD_0).field(GETFIELD, CLS_LEVEL_TICKS, "containersToTick", QUEUE).local(ALOAD, 9)
            .call(INVOKEINTERFACE, "java/util/Queue", "add", "(Ljava/lang/Object;)Z").op(POP);
        require(c.index == next && c.branch(GOTO) == loop && c.index == exit);
        c.op(RETURN).end();
        return value;
    }

    private static final class ScanTransform extends IndexedTransform {
        private final int value;
        private int active, outer, min;
        private Label start;

        ScanTransform(int value) { this.value = value; }

        @Override
        public void atStart(CodeBuilder b) {
            active = b.allocateLocal(TypeKind.INT);
            outer = b.allocateLocal(TypeKind.INT);
            min = b.allocateLocal(TypeKind.LONG);
            start = b.newLabel();
            Label simCheck = b.newLabel();
            Label fullScan = b.newLabel();
            MethodTypeDesc simDesc = ofDescriptor(
                "(Ljava/lang/Object;JL" + MAP + ";" + LONG_OBJ_MAP + LONG_PRED + QUEUE + ")Z");
            b.invokestatic(GATES, "isFutureEnabled", ofDescriptor("()Z")).istore(active)
                .iconst_0().istore(outer).ldc(Long.MAX_VALUE).lstore(min)
                .iload(active).ifeq(simCheck)
                .aload(0).getfield(TICKS, VALID, CD_boolean).ifeq(simCheck)
                .lload(1).aload(0).getfield(TICKS, MIN, CD_long).lcmp().ifge(simCheck);
            count(b, "futureSkips");
            b.return_().labelBinding(simCheck)
                .aload(0).getfield(TICKS, DEPTH, CD_int).ifne(fullScan)
                .aload(0).getfield(TICKS, SIM_CHUNKS, CD_Object).ifnull(fullScan)
                .invokestatic(GATES, "isSimEnabled", ofDescriptor("()Z")).ifeq(fullScan)
                // Do not retain a partial deadline floor when skipping out-of-range containers.
                .aload(0).iconst_0().putfield(TICKS, VALID, CD_boolean)
                .aload(0).getfield(TICKS, SIM_CHUNKS, CD_Object)
                .lload(1)
                .aload(0).getfield(TICKS, NEXT, ClassDesc.ofDescriptor("L" + MAP + ";"))
                .aload(0).getfield(TICKS, "allContainers", ClassDesc.ofDescriptor(LONG_OBJ_MAP))
                .aload(0).getfield(TICKS, "tickCheck", ClassDesc.ofDescriptor(LONG_PRED))
                .aload(0).getfield(TICKS, "containersToTick", ClassDesc.ofDescriptor(QUEUE))
                .invokestatic(HELPERS, "trySortFromSimChunks", simDesc)
                .ifeq(fullScan)
                .return_()
                .labelBinding(fullScan)
                .iload(active).ifeq(start)
                .aload(0).getfield(TICKS, DEPTH, CD_int).ifThenElse(IFEQ,
                    first -> first.iconst_1().istore(outer).aload(0).iconst_0().putfield(TICKS, VALID, CD_boolean)
                        .aload(0).iconst_0().putfield(TICKS, DIRTY, CD_boolean),
                    nested -> nested.aload(0).iconst_1().putfield(TICKS, DIRTY, CD_boolean))
                .aload(0).dup().getfield(TICKS, DEPTH, CD_int).iconst_1().iadd().putfield(TICKS, DEPTH, CD_int)
                .labelBinding(start);
        }

        private void decrement(CodeBuilder b) {
            b.aload(0).dup().getfield(TICKS, DEPTH, CD_int).iconst_1().isub().putfield(TICKS, DEPTH, CD_int);
        }

        @Override
        void emit(CodeBuilder b, Instruction i, int n) {
            if (n == value) {
                b.with(i).iload(active).ifThen(track -> track.dup2().lload(min)
                    .invokestatic(ofInternalName("java/lang/Math"), "min", ofDescriptor("(JJ)J")).lstore(min));
            } else if (i.opcode() == RETURN) {
                Label end = b.newLabel(), done = b.newLabel(), handler = b.newLabel();
                b.labelBinding(end).iload(active).ifeq(done);
                decrement(b);
                b.iload(outer).ifeq(done).aload(0).getfield(TICKS, DIRTY, CD_boolean).ifne(done)
                    .invokestatic(GATES, "isFutureEnabled", ofDescriptor("()Z")).ifeq(done)
                    .aload(0).lload(min).putfield(TICKS, MIN, CD_long)
                    .aload(0).iconst_1().putfield(TICKS, VALID, CD_boolean).labelBinding(done).return_()
                    .labelBinding(handler).iload(active).ifThen(this::decrement)
                    .athrow().exceptionCatchAll(start, end, handler);
            } else b.with(i);
        }
    }

    private static void spawnFields(ClassModel model, List<FieldSpec> fields, List<MethodSpec> methods) {
        for (String name : List.of("canSpawn", "afterSpawn", "canSpawnForCategoryLocal")) {
            String desc = switch (name) {
                case "canSpawn" -> CAN_SPAWN;
                case "afterSpawn" -> AFTER_SPAWN;
                default -> LOCAL_CAP;
            };
            require(model.methods().stream().anyMatch(m -> m.methodName().equalsString(name)
                && m.methodType().equalsString(desc) && (m.flags().flagsMask() & ACC_STATIC) == 0 && m.code().isPresent()));
        }
        ClassDesc owner = ofInternalName(CLS_SPAWN_STATE);
        for (String suffix : List.of("SpawnPredicate", "AfterSpawnCallback")) {
            String field = "marrow$" + Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1);
            String get = "marrow$get" + suffix, set = "marrow$set" + suffix;
            require(model.methods().stream().noneMatch(m -> m.methodName().equalsString(get)
                || m.methodName().equalsString(set)));
            fields.add(new FieldSpec(PRIVATE_FIELD, field, "Ljava/lang/Object;"));
            methods.add(new MethodSpec(ACC_PUBLIC | ACC_SYNTHETIC, get, "()Ljava/lang/Object;",
                b -> b.aload(0).getfield(owner, field, CD_Object).areturn()));
            methods.add(new MethodSpec(ACC_PUBLIC | ACC_SYNTHETIC, set, "(Ljava/lang/Object;)V",
                b -> b.aload(0).aload(1).putfield(owner, field, CD_Object).return_()));
        }
    }

    private static void spawnCallbacks(ClassModel model, Map<MethodModel, CodeTransform> edits) {
        String args = "L" + CLS_SERVER_LEVEL + ";L" + CHUNK + ";";
        Code c = new Code(model, "spawnForChunk", "(" + args + "L" + CLS_SPAWN_STATE + ";" + LIST + ")V", true);
        require(c.insns.stream().filter(InvokeDynamicInstruction.class::isInstance).count() == 2);
        int cap = c.unique(i -> i instanceof InvokeInstruction inv && inv.name().equalsString("canSpawnForCategoryLocal"));
        c.at(cap - 4).op(ALOAD_2).local(ALOAD, 6).op(ALOAD_1).call(INVOKEVIRTUAL, CHUNK, "getPos", "()L" + LEVEL + "ChunkPos;")
            .call(INVOKEVIRTUAL, CLS_SPAWN_STATE, "canSpawnForCategoryLocal", LOCAL_CAP);
        int skip = c.branch(IFEQ);
        c.local(ALOAD, 6).op(ALOAD_0).op(ALOAD_1);
        int test = binding(c, "test", "SpawnPredicate", "canSpawn", CAN_SPAWN);
        int run = binding(c, "run", "AfterSpawnCallback", "afterSpawn", AFTER_SPAWN);
        c.call(INVOKESTATIC, CLS_NATURAL_SPAWNER, "spawnCategoryForChunk",
            "(Lnet/minecraft/world/entity/MobCategory;" + args + "L" + CLS_NATURAL_SPAWNER
                + "$SpawnPredicate;L" + CLS_NATURAL_SPAWNER + "$AfterSpawnCallback;)V");
        require(c.index == skip);
        edits.put(c.method, new IndexedTransform() {
            @Override
            void emit(CodeBuilder b, Instruction i, int n) {
                if (n == test || n == run) cachedBinding(b, i, n == test ? "SpawnPredicate" : "AfterSpawnCallback");
                else b.with(i);
            }
        });
    }

    private static int binding(Code c, String name, String suffix, String target, String desc) {
        c.op(ALOAD_2).op(DUP).call(INVOKESTATIC, "java/util/Objects", "requireNonNull",
            "(Ljava/lang/Object;)Ljava/lang/Object;").op(POP);
        int index = c.index;
        var indy = (InvokeDynamicInstruction) c.next();
        require(indy.name().equalsString(name)
            && indy.type().equalsString("(L" + CLS_SPAWN_STATE + ";)L" + CLS_NATURAL_SPAWNER + "$" + suffix + ";"));
        checkLambda(indy, 5, CLS_SPAWN_STATE, target, desc);
        var arguments = indy.invokedynamic().bootstrap().arguments();
        MethodTypeDesc sam = ofDescriptor(desc.replace("L" + LEVEL + "Level;", "L" + CLS_SERVER_LEVEL + ";"));
        require(arguments.getFirst().constantValue().equals(sam) && arguments.getLast().constantValue().equals(sam));
        return index;
    }

    // Inspect the constant pool only. No bootstrap is linked during transformation.
    private static void checkLambda(InvokeDynamicInstruction indy, int kind, String owner, String target, String desc) {
        var bootstrap = indy.invokedynamic().bootstrap();
        var factory = bootstrap.bootstrapMethod().reference();
        require(bootstrap.bootstrapMethod().kind() == 6 && factory.owner().asInternalName().equals("java/lang/invoke/LambdaMetafactory")
            && factory.name().equalsString("metafactory") && bootstrap.arguments().size() == 3);
        var impl = (MethodHandleEntry) bootstrap.arguments().get(1);
        var ref = impl.reference();
        require(impl.kind() == kind && ref.owner().asInternalName().equals(owner)
            && ref.name().equalsString(target) && ref.type().equalsString(desc));
    }

    private static void cachedBinding(CodeBuilder b, Instruction indy, String suffix) {
        Label vanilla = b.newLabel(), miss = b.newLabel(), bind = b.newLabel(), done = b.newLabel();
        int cache = b.allocateLocal(TypeKind.REFERENCE);
        ClassDesc callback = ofInternalName(CLS_NATURAL_SPAWNER + "$" + suffix);
        // The checked receiver stays on the operand stack until the original binding consumes it.
        b.invokestatic(GATES, "isSpawnEnabled", ofDescriptor("()Z")).ifeq(vanilla)
            .dup().instanceOf(BRIDGE).ifeq(vanilla)
            .dup().checkcast(BRIDGE).invokeinterface(BRIDGE, "marrow$get" + suffix, ofDescriptor("()Ljava/lang/Object;"))
            .dup().ifnull(miss).swap().pop().checkcast(callback);
        count(b, "spawnHits");
        b.goto_(done).labelBinding(miss).pop().dup().checkcast(BRIDGE).astore(cache).goto_(bind)
            .labelBinding(vanilla).aconst_null().astore(cache)
            .labelBinding(bind).with(indy).aload(cache).ifnull(done)
            .dup().aload(cache).swap().invokeinterface(BRIDGE, "marrow$set" + suffix, ofDescriptor("(Ljava/lang/Object;)V"))
            .labelBinding(done);
    }
}
