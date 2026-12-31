package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.FieldAccessor;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.InvokeMatch;
import java.lang.classfile.ClassHierarchyResolver;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/** Optional 26.4.1 client hooks that shorten the waits between opening a world and its first view. */
public final class Mc264JoinAccelHooks {
    public static final String RUNTIME = "com/marrow/mc264/JoinAccel";
    public static final String CLS_SERVER = "net/minecraft/server/MinecraftServer";
    public static final String CLS_PACKET_PROCESSOR = "net/minecraft/network/PacketProcessor";
    public static final String CLS_LEVEL_LOAD_TRACKER = "net/minecraft/client/multiplayer/LevelLoadTracker";
    public static final String CLS_RENDER_SECTION =
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection";

    public interface ServerBridge {
        void marrow$setNextTickTimeNanos(long nanos);
    }

    public interface PacketProcessorBridge {
        Queue<?> marrow$queuedPackets();
    }

    private record Bridge(Class<?> type, FieldAccessor accessor) {}

    private static final InvokeMatch GET_MILLIS = InvokeMatch.all("net/minecraft/util/Util", "getMillis", "()J");

    private static final Map<String, List<Hook>> HOOKS = Map.of(
        CLS_SERVER, List.of(Hook.redirectInvoke("waitForTasks", "()V",
            InvokeMatch.all("java/util/concurrent/locks/LockSupport", "parkNanos", "(Ljava/lang/Object;J)V"),
            RUNTIME, "parkServer", "(Ljava/lang/Object;JL" + CLS_SERVER + ";)V", Arg.THIS)),
        CLS_LEVEL_LOAD_TRACKER, List.of(Hook.redirectInvoke("isLevelReady", "()Z", GET_MILLIS,
            RUNTIME, "closeDelayClock", "()J")),
        CLS_RENDER_SECTION, List.of(Hook.redirectInvoke("updateUploadTime", "()V", GET_MILLIS,
            RUNTIME, "sectionUploadTime", "()J")));

    private static final Map<String, Bridge> BRIDGES = Map.of(
        CLS_SERVER, new Bridge(ServerBridge.class,
            new FieldAccessor("nextTickTimeNanos", "J", null, "marrow$setNextTickTimeNanos")),
        CLS_PACKET_PROCESSOR, new Bridge(PacketProcessorBridge.class,
            new FieldAccessor("packetsToBeHandled", "Ljava/util/Queue;", "marrow$queuedPackets", null)));

    private static final Set<String> TARGETS =
        Set.of(CLS_SERVER, CLS_PACKET_PROCESSOR, CLS_LEVEL_LOAD_TRACKER, CLS_RENDER_SECTION);

    private Mc264JoinAccelHooks() {}

    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? Set.of() : TARGETS;
    }

    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return internalName != null && targetClasses(dedicatedServer).contains(internalName);
    }

    public static byte[] patchClass(
        String internalName, byte[] classBytes, boolean dedicatedServer, ClassHierarchyResolver resolver
    ) {
        if (classBytes == null || !isTargetClass(internalName, dedicatedServer)) {
            return null;
        }
        byte[] hooked = HOOKS.containsKey(internalName)
            ? ClassFileHooker.apply(classBytes, HOOKS.get(internalName), List.of(), resolver)
            : classBytes;
        Bridge bridge = BRIDGES.get(internalName);
        if (hooked == null || bridge == null) {
            return hooked;
        }
        return ClassFileHooker.implementFieldAccessors(
            hooked, bridge.type.getName().replace('.', '/'), List.of(bridge.accessor), resolver);
    }
}
