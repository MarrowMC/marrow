package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.FieldSpec;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.InvokeMatch;
import com.marrow.hostcore.ClassFileHooker.MethodSpec;
import java.io.IOException;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Optional, default-off JDK 25 {@link ClassFileHooker} patch set for Minecraft {@code 26.4.1}
 * Anvil region-file storage acceleration.
 *
 * <p>Kept separate from {@link Mc264Hooks} and references zero Minecraft or LWJGL types so
 * {@link HostCoreAgent} can eagerly initialize it before registering its transformer. Targets both
 * client (integrated server) and dedicated server sides, disjoint from all other patch sets.
 * Runtime hooks are inactive on bare Marrow until {@code StorageAccelState.storageAccel} is enabled
 * ({@code -Dmarrow.accel.storage=true} or {@code -Dmarrow.accel.force=true}).
 */
public final class Mc264StorageAccelHooks {

    public static final String STATE = "com/marrow/mc264/StorageAccelState";
    public static final String RUNTIME = "com/marrow/mc264/StorageAccelRuntime";

    public static final String CLS_REGION_FILE_STORAGE =
        "net/minecraft/world/level/chunk/storage/RegionFileStorage";
    public static final String CLS_REGION_FILE =
        "net/minecraft/world/level/chunk/storage/RegionFile";
    public static final String CLS_REGION_FILE_COMMIT_OP =
        "net/minecraft/world/level/chunk/storage/RegionFile$CommitOp";
    public static final String CLS_REGION_FILE_VERSION =
        "net/minecraft/world/level/chunk/storage/RegionFileVersion";
    public static final String CLS_REGION_BITMAP =
        "net/minecraft/world/level/chunk/storage/RegionBitmap";
    public static final String CLS_IO_WORKER =
        "net/minecraft/world/level/chunk/storage/IOWorker";
    private static final String CLS_COMPLETABLE_FUTURE =
        "java/util/concurrent/CompletableFuture";

    public static final String STORAGE_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264StorageAccelHooks$RegionFileStorageBridge";
    public static final String REGION_FILE_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264StorageAccelHooks$RegionFileBridge";

    /**
     * Synthetic field and private-method bridge injected onto {@code RegionFileStorage} so
     * {@code StorageAccelRuntime} inspects existing region files without reflection or creating
     * empty {@code .mca} files on {@code null} writes.
     */
    public interface RegionFileStorageBridge {
        Object marrow$getRegionFile(Object chunkPos, boolean create) throws IOException;

        Object marrow$regionCache();
    }

    /**
     * Synthetic state holder and private-member bridge injected onto {@code RegionFile} so
     * {@code StorageAccelRuntime} batches header writes, defers sector freeing and {@code .mcc}
     * deletion until header commit, and skips redundant {@code force(true)} calls on clean files
     * with zero global maps and zero reflection.
     */
    public interface RegionFileBridge {
        boolean marrow$isSync();

        boolean marrow$isDirtyForForce();

        void marrow$setDirtyForForce(boolean dirty);

        Object marrow$getStorageState();

        void marrow$setStorageState(Object state);

        Object marrow$fileChannel();

        Object marrow$usedSectors();

        Object marrow$offsets();

        void marrow$writeHeader() throws IOException;

        void marrow$padToFullSector() throws IOException;

        Object marrow$externalChunkPath(Object chunkPos);
    }

    private static final String FIELD_SYNC = "marrow$sync";
    private static final String FIELD_DIRTY_FOR_FORCE = "marrow$dirtyForForce";
    private static final String FIELD_STORAGE_STATE = "marrow$storageState";

    private static final String D_CHUNK_POS = "Lnet/minecraft/world/level/ChunkPos;";
    private static final String D_COMPOUND_TAG = "Lnet/minecraft/nbt/CompoundTag;";
    private static final String D_REGION_STORAGE_INFO =
        "Lnet/minecraft/world/level/chunk/storage/RegionStorageInfo;";
    private static final String D_REGION_FILE_STORAGE = "L" + CLS_REGION_FILE_STORAGE + ";";
    private static final String D_REGION_FILE = "L" + CLS_REGION_FILE + ";";
    private static final String D_REGION_FILE_VERSION = "L" + CLS_REGION_FILE_VERSION + ";";
    private static final String D_REGION_BITMAP = "L" + CLS_REGION_BITMAP + ";";
    private static final String D_PENDING_STORE =
        "Lnet/minecraft/world/level/chunk/storage/IOWorker$PendingStore;";
    private static final String D_PATH = "Ljava/nio/file/Path;";
    private static final String D_BYTE_BUFFER = "Ljava/nio/ByteBuffer;";
    private static final String D_INT_BUFFER = "Ljava/nio/IntBuffer;";
    private static final String D_FILE_CHANNEL = "Ljava/nio/channels/FileChannel;";
    private static final String D_OUTPUT_STREAM = "Ljava/io/OutputStream;";
    private static final String D_SEQUENCED_MAP = "Ljava/util/SequencedMap;";
    private static final String D_LINKED_LONG2OBJ =
        "Lit/unimi/dsi/fastutil/longs/Long2ObjectLinkedOpenHashMap;";

    private static final String DESC_RF_INIT_5 =
        "(" + D_REGION_STORAGE_INFO + D_PATH + D_PATH + D_REGION_FILE_VERSION + "Z)V";
    private static final String DESC_RF_WRITE = "(" + D_CHUNK_POS + D_BYTE_BUFFER + ")V";
    private static final String DESC_RF_CLEAR = "(" + D_CHUNK_POS + ")V";
    private static final String DESC_RFS_WRITE = "(" + D_CHUNK_POS + D_COMPOUND_TAG + ")V";
    private static final String DESC_IOW_RUN_STORE = "(" + D_CHUNK_POS + D_PENDING_STORE + ")V";

    private static final ClassDesc CD_RUNTIME = ClassDesc.ofInternalName(RUNTIME);
    private static final ClassDesc CD_REGION_FILE_STORAGE =
        ClassDesc.ofInternalName(CLS_REGION_FILE_STORAGE);
    private static final ClassDesc CD_REGION_FILE = ClassDesc.ofInternalName(CLS_REGION_FILE);
    private static final ClassDesc CD_CHUNK_POS = ClassDesc.ofDescriptor(D_CHUNK_POS);
    private static final ClassDesc CD_PATH = ClassDesc.ofDescriptor(D_PATH);
    private static final ClassDesc CD_FILE_CHANNEL = ClassDesc.ofDescriptor(D_FILE_CHANNEL);
    private static final ClassDesc CD_REGION_BITMAP = ClassDesc.ofDescriptor(D_REGION_BITMAP);
    private static final ClassDesc CD_INT_BUFFER = ClassDesc.ofDescriptor(D_INT_BUFFER);
    private static final ClassDesc CD_LINKED_LONG2OBJ = ClassDesc.ofDescriptor(D_LINKED_LONG2OBJ);

    private static final Map<String, List<Hook>> HOOKS = Map.of(
        CLS_REGION_FILE_STORAGE, List.of(
            Hook.headVeto(
                "write",
                DESC_RFS_WRITE,
                RUNTIME,
                "onStorageWrite",
                "(" + D_REGION_FILE_STORAGE + D_CHUNK_POS + D_COMPOUND_TAG + ")Z",
                Arg.THIS,
                Arg.aload(1),
                Arg.aload(2)
            )
        ),
        CLS_REGION_FILE, List.of(
            Hook.head(
                "clear",
                DESC_RF_CLEAR,
                RUNTIME,
                "onRegionBeforeClear",
                "(" + D_REGION_FILE + D_CHUNK_POS + ")V",
                Arg.THIS,
                Arg.aload(1)
            ),
            Hook.headVeto(
                "flush",
                "()V",
                RUNTIME,
                "onRegionFlush",
                "(" + D_REGION_FILE + ")Z",
                Arg.THIS
            ),
            Hook.headVeto(
                "close",
                "()V",
                RUNTIME,
                "onRegionClose",
                "(" + D_REGION_FILE + ")Z",
                Arg.THIS
            )
        ),
        CLS_REGION_FILE_VERSION, List.of(
            Hook.tailFilterReturn(
                "getSelected",
                "()" + D_REGION_FILE_VERSION,
                RUNTIME,
                "filterSelectedVersion",
                "(" + D_REGION_FILE_VERSION + ")" + D_REGION_FILE_VERSION
            ),
            Hook.headOverrideRef(
                "wrap",
                "(" + D_OUTPUT_STREAM + ")" + D_OUTPUT_STREAM,
                RUNTIME,
                "tryWrapOutputStream",
                "(" + D_REGION_FILE_VERSION + D_OUTPUT_STREAM + ")" + D_OUTPUT_STREAM,
                Arg.THIS,
                Arg.aload(1)
            )
        ),
        CLS_IO_WORKER, List.of(
            Hook.afterInvoke(
                "runStore",
                DESC_IOW_RUN_STORE,
                InvokeMatch.first(CLS_REGION_FILE_STORAGE, "write", DESC_RFS_WRITE),
                RUNTIME,
                "onIoWorkerAfterStore",
                "(" + D_SEQUENCED_MAP + D_REGION_FILE_STORAGE + ")V",
                Arg.field(CLS_IO_WORKER, "pendingWrites", D_SEQUENCED_MAP),
                Arg.field(CLS_IO_WORKER, "storage", D_REGION_FILE_STORAGE)
            ),
            Hook.afterInvoke(
                "runStore",
                DESC_IOW_RUN_STORE,
                InvokeMatch.first(CLS_COMPLETABLE_FUTURE, "completeExceptionally", "(Ljava/lang/Throwable;)Z"),
                RUNTIME,
                "onIoWorkerAfterStoreFailure",
                "(" + D_SEQUENCED_MAP + D_REGION_FILE_STORAGE + ")V",
                Arg.field(CLS_IO_WORKER, "pendingWrites", D_SEQUENCED_MAP),
                Arg.field(CLS_IO_WORKER, "storage", D_REGION_FILE_STORAGE)
            )
        )
    );

    private static final Set<String> ALL_TARGETS = Set.of(
        CLS_REGION_FILE_STORAGE,
        CLS_REGION_FILE,
        CLS_REGION_FILE_VERSION,
        CLS_IO_WORKER
    );

    private Mc264StorageAccelHooks() {}

    /** Returns the immutable set of internal class names targeted on both client and dedicated server. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return ALL_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is patched by this hook set. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return internalName != null && ALL_TARGETS.contains(internalName);
    }

    /** Returns the declarative {@link Hook} entries for {@code internalName}. */
    public static List<Hook> hooksFor(String internalName, boolean dedicatedServer) {
        if (internalName == null) {
            return List.of();
        }
        return HOOKS.getOrDefault(internalName, List.of());
    }

    /**
     * Idempotently patches a single Minecraft {@code 26.4.1} storage classfile.
     *
     * @return patched classfile bytes, or {@code null} when {@code internalName} is not targeted,
     *         {@code classBytes} is {@code null}, or the class is already patched
     * @throws IllegalStateException if a required target method or bytecode anchor is missing
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        ClassHierarchyResolver resolver
    ) {
        if (internalName == null || classBytes == null || !ALL_TARGETS.contains(internalName)) {
            return null;
        }
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.offlineResolver(null);
        return switch (internalName) {
            case CLS_REGION_FILE_STORAGE -> patchRegionFileStorage(classBytes, eff);
            case CLS_REGION_FILE -> patchRegionFile(classBytes, eff);
            case CLS_REGION_FILE_VERSION -> patchRegionFileVersion(classBytes, eff);
            case CLS_IO_WORKER -> patchIoWorker(classBytes, eff);
            default -> null;
        };
    }

    private static boolean hasInterface(ClassModel model, String internalName) {
        for (ClassEntry ce : model.interfaces()) {
            if (internalName.equals(ce.asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean methodInvokes(
        ClassModel model, String methodName, String methodDesc, String targetOwner, String targetName
    ) {
        for (MethodModel mm : model.methods()) {
            if (methodName.equals(mm.methodName().stringValue())
                && methodDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv
                        && targetOwner.equals(inv.owner().asInternalName())
                        && targetName.equals(inv.name().stringValue())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void require(boolean cond, String cls, String detail) {
        if (!cond) {
            throw new IllegalStateException("Mc264StorageAccelHooks: missing anchor in " + cls + ": " + detail);
        }
    }

    private static byte[] patchRegionFileStorage(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, STORAGE_BRIDGE_INTERNAL)) {
            return null;
        }
        List<MethodSpec> bridgeMethods = List.of(
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$getRegionFile",
                "(Ljava/lang/Object;Z)Ljava/lang/Object;",
                code -> {
                    code.aload(0);
                    code.aload(1);
                    code.checkcast(CD_CHUNK_POS);
                    code.iload(2);
                    code.invokevirtual(
                        CD_REGION_FILE_STORAGE,
                        "getRegionFile",
                        MethodTypeDesc.of(CD_REGION_FILE, CD_CHUNK_POS, ConstantDescs.CD_boolean)
                    );
                    code.areturn();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$regionCache",
                "()Ljava/lang/Object;",
                code -> {
                    code.aload(0);
                    code.getfield(CD_REGION_FILE_STORAGE, "regionCache", CD_LINKED_LONG2OBJ);
                    code.areturn();
                }
            )
        );
        return ClassFileHooker.apply(
            classBytes,
            HOOKS.get(CLS_REGION_FILE_STORAGE),
            List.of(),
            List.of(STORAGE_BRIDGE_INTERNAL),
            bridgeMethods,
            resolver
        );
    }

    private static byte[] patchRegionFile(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel initialModel = cf.parse(classBytes);
        if (hasInterface(initialModel, REGION_FILE_BRIDGE_INTERNAL)) {
            return null;
        }

        List<FieldSpec> fields = List.of(
            new FieldSpec(ClassFile.ACC_PRIVATE | ClassFile.ACC_VOLATILE, FIELD_SYNC, "Z"),
            new FieldSpec(ClassFile.ACC_PRIVATE | ClassFile.ACC_VOLATILE, FIELD_DIRTY_FOR_FORCE, "Z"),
            new FieldSpec(ClassFile.ACC_PRIVATE | ClassFile.ACC_VOLATILE, FIELD_STORAGE_STATE, "Ljava/lang/Object;")
        );
        List<MethodSpec> bridgeMethods = List.of(
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$isSync",
                "()Z",
                code -> {
                    code.aload(0);
                    code.getfield(CD_REGION_FILE, FIELD_SYNC, ConstantDescs.CD_boolean);
                    code.ireturn();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$isDirtyForForce",
                "()Z",
                code -> {
                    code.aload(0);
                    code.getfield(CD_REGION_FILE, FIELD_DIRTY_FOR_FORCE, ConstantDescs.CD_boolean);
                    code.ireturn();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$setDirtyForForce",
                "(Z)V",
                code -> {
                    code.aload(0);
                    code.iload(1);
                    code.putfield(CD_REGION_FILE, FIELD_DIRTY_FOR_FORCE, ConstantDescs.CD_boolean);
                    code.return_();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$getStorageState",
                "()Ljava/lang/Object;",
                code -> {
                    code.aload(0);
                    code.getfield(CD_REGION_FILE, FIELD_STORAGE_STATE, ConstantDescs.CD_Object);
                    code.areturn();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$setStorageState",
                "(Ljava/lang/Object;)V",
                code -> {
                    code.aload(0);
                    code.aload(1);
                    code.putfield(CD_REGION_FILE, FIELD_STORAGE_STATE, ConstantDescs.CD_Object);
                    code.return_();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$fileChannel",
                "()Ljava/lang/Object;",
                code -> {
                    code.aload(0);
                    code.getfield(CD_REGION_FILE, "file", CD_FILE_CHANNEL);
                    code.areturn();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$usedSectors",
                "()Ljava/lang/Object;",
                code -> {
                    code.aload(0);
                    code.getfield(CD_REGION_FILE, "usedSectors", CD_REGION_BITMAP);
                    code.areturn();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$offsets",
                "()Ljava/lang/Object;",
                code -> {
                    code.aload(0);
                    code.getfield(CD_REGION_FILE, "offsets", CD_INT_BUFFER);
                    code.areturn();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$writeHeader",
                "()V",
                code -> {
                    code.aload(0);
                    code.invokevirtual(CD_REGION_FILE, "writeHeader", MethodTypeDesc.of(ConstantDescs.CD_void));
                    code.return_();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$padToFullSector",
                "()V",
                code -> {
                    code.aload(0);
                    code.invokevirtual(CD_REGION_FILE, "padToFullSector", MethodTypeDesc.of(ConstantDescs.CD_void));
                    code.return_();
                }
            ),
            new MethodSpec(
                ClassFile.ACC_PUBLIC,
                "marrow$externalChunkPath",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                code -> {
                    code.aload(0);
                    code.aload(1);
                    code.checkcast(CD_CHUNK_POS);
                    code.invokevirtual(
                        CD_REGION_FILE,
                        "getExternalChunkPath",
                        MethodTypeDesc.of(CD_PATH, CD_CHUNK_POS)
                    );
                    code.areturn();
                }
            )
        );

        byte[] hooked = ClassFileHooker.apply(
            classBytes,
            HOOKS.get(CLS_REGION_FILE),
            fields,
            List.of(REGION_FILE_BRIDGE_INTERNAL),
            bridgeMethods,
            resolver
        );
        ClassModel model = cf.parse(hooked);

        MethodTypeDesc descBeforeWrite =
            MethodTypeDesc.ofDescriptor("(" + D_REGION_FILE + D_BYTE_BUFFER + ")V");
        MethodTypeDesc descWriteHeader =
            MethodTypeDesc.ofDescriptor("(" + D_REGION_FILE + D_CHUNK_POS + ")V");
        MethodTypeDesc descShouldDeferCommit =
            MethodTypeDesc.ofDescriptor("(" + D_REGION_FILE + D_CHUNK_POS + ")Z");
        MethodTypeDesc descFreeSectors =
            MethodTypeDesc.ofDescriptor("(" + D_REGION_BITMAP + "II" + D_REGION_FILE + ")V");
        MethodTypeDesc descAfterWrite =
            MethodTypeDesc.ofDescriptor("(" + D_REGION_FILE + ")V");

        boolean[] matched = new boolean[7];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String mName = mm.methodName().stringValue();
                    String mDesc = mm.methodType().stringValue();
                    if ("<init>".equals(mName) && DESC_RF_INIT_5.equals(mDesc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                matched[0] = true;
                                code.aload(0);
                                code.iload(5);
                                code.putfield(CD_REGION_FILE, FIELD_SYNC, ConstantDescs.CD_boolean);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("clear".equals(mName) && DESC_RF_CLEAR.equals(mDesc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            code.with(el);
                            if (el instanceof InvokeInstruction inv
                                && CLS_REGION_FILE.equals(inv.owner().asInternalName())
                                && "writeHeader".equals(inv.name().stringValue())
                                && "()V".equals(inv.type().stringValue())) {
                                matched[6] = true;
                                code.aload(0);
                                code.iconst_1();
                                code.putfield(CD_REGION_FILE, FIELD_DIRTY_FOR_FORCE, ConstantDescs.CD_boolean);
                            }
                        }));
                        return;
                    }
                    if ("write".equals(mName) && DESC_RF_WRITE.equals(mDesc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                matched[1] = true;
                                code.aload(0);
                                code.iconst_1();
                                code.putfield(CD_REGION_FILE, FIELD_DIRTY_FOR_FORCE, ConstantDescs.CD_boolean);
                                code.aload(0);
                                code.aload(2);
                                code.invokestatic(CD_RUNTIME, "onRegionBeforeWrite", descBeforeWrite);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                if (el instanceof InvokeInstruction inv) {
                                    String owner = inv.owner().asInternalName();
                                    String name = inv.name().stringValue();
                                    String desc = inv.type().stringValue();
                                    if (CLS_REGION_FILE.equals(owner) && "writeHeader".equals(name) && "()V".equals(desc)) {
                                        matched[2] = true;
                                        code.aload(1);
                                        code.invokestatic(CD_RUNTIME, "onWriteHeaderInWrite", descWriteHeader);
                                        return;
                                    }
                                    if (CLS_REGION_FILE_COMMIT_OP.equals(owner) && "run".equals(name) && "()V".equals(desc)) {
                                        matched[3] = true;
                                        code.aload(0);
                                        code.aload(1);
                                        code.invokestatic(CD_RUNTIME, "shouldDeferCommitOp", descShouldDeferCommit);
                                        Label runNow = code.newLabel();
                                        Label done = code.newLabel();
                                        code.ifeq(runNow);
                                        code.pop();
                                        code.goto_(done);
                                        code.labelBinding(runNow);
                                        code.with(el);
                                        code.labelBinding(done);
                                        return;
                                    }
                                    if (CLS_REGION_BITMAP.equals(owner) && "free".equals(name) && "(II)V".equals(desc)) {
                                        matched[4] = true;
                                        code.aload(0);
                                        code.invokestatic(CD_RUNTIME, "onFreeSectorsInWrite", descFreeSectors);
                                        return;
                                    }
                                }
                                if (el instanceof ReturnInstruction) {
                                    matched[5] = true;
                                    code.aload(0);
                                    code.invokestatic(CD_RUNTIME, "onRegionAfterWrite", descAfterWrite);
                                }
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }
        });
        require(matched[0], CLS_REGION_FILE, "<init>" + DESC_RF_INIT_5);
        require(matched[1], CLS_REGION_FILE, "write" + DESC_RF_WRITE);
        require(matched[2], CLS_REGION_FILE, "writeHeader()V in write");
        require(matched[3], CLS_REGION_FILE, "CommitOp.run()V in write");
        require(matched[4], CLS_REGION_FILE, "RegionBitmap.free(II)V in write");
        require(matched[5], CLS_REGION_FILE, "return in write");
        require(matched[6], CLS_REGION_FILE, "writeHeader()V in clear");
        return out;
    }

    private static byte[] patchRegionFileVersion(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (methodInvokes(model, "getSelected", "()" + D_REGION_FILE_VERSION, RUNTIME, "filterSelectedVersion")) {
            return null;
        }
        return ClassFileHooker.apply(classBytes, HOOKS.get(CLS_REGION_FILE_VERSION), List.of(), resolver);
    }

    private static byte[] patchIoWorker(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (methodInvokes(model, "runStore", DESC_IOW_RUN_STORE, RUNTIME, "onIoWorkerAfterStore")) {
            return null;
        }
        return ClassFileHooker.apply(classBytes, HOOKS.get(CLS_IO_WORKER), List.of(), resolver);
    }
}
