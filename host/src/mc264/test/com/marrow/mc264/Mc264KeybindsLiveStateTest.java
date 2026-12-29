package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.ToggleKeyMapping;
import net.minecraft.server.Bootstrap;

/** Unit and bytecode-invariant tests for {@link Mc264Keybinds} idle live-state skip (#3932). */
public final class Mc264KeybindsLiveStateTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void verifyKeyMappingWriteSites() throws Exception {
        ClassLoader cl = Mc264KeybindsLiveStateTest.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream("net/minecraft/client/KeyMapping.class")) {
            check(in != null, "KeyMapping.class present on classpath");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            Set<String> downWriters = new HashSet<>();
            Set<String> clickWriters = new HashSet<>();
            for (MethodModel mm : cm.methods()) {
                var codeOpt = mm.code();
                if (codeOpt.isEmpty()) {
                    continue;
                }
                String mName = mm.methodName().stringValue();
                for (CodeElement el : codeOpt.get()) {
                    if (el instanceof FieldInstruction fi && fi.opcode() == Opcode.PUTFIELD
                        && "net/minecraft/client/KeyMapping".equals(fi.owner().asInternalName())) {
                        String fn = fi.name().stringValue();
                        if ("isDown".equals(fn)) {
                            downWriters.add(mName);
                        } else if ("clickCount".equals(fn)) {
                            clickWriters.add(mName);
                        }
                    }
                }
            }
            check(downWriters.equals(Set.of("setDown")),
                "KeyMapping.isDown writers must be {setDown}, got " + downWriters);
            check(Set.of("consumeClick", "release", "lambda$click$0").containsAll(clickWriters)
                && clickWriters.contains("lambda$click$0"),
                "KeyMapping.clickCount writers unexpected: " + clickWriters);
        }
        try (InputStream in = cl.getResourceAsStream("net/minecraft/client/ToggleKeyMapping.class")) {
            check(in != null, "ToggleKeyMapping.class present on classpath");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean overridesIsDown = cm.methods().stream()
                .anyMatch(mm -> "isDown".equals(mm.methodName().stringValue()));
            boolean overridesConsume = cm.methods().stream()
                .anyMatch(mm -> "consumeClick".equals(mm.methodName().stringValue()));
            check(!overridesIsDown && !overridesConsume,
                "ToggleKeyMapping does not override isDown or consumeClick");
        }
    }

    public static void main(String[] args) throws Exception {
        // 1. Pure gate checks (slim 18-JAR compile-only CP safe).
        check(!Mc264Keybinds.shouldScanLiveState(
            true, false, false, false, false, false, false, false, true, true, 0, 0),
            "clean idle in-game skips");
        check(Mc264Keybinds.shouldScanLiveState(
            false, false, false, false, false, false, false, false, true, true, 0, 0),
            "unsent initial revision scans");
        check(Mc264Keybinds.shouldScanLiveState(
            true, true, false, false, false, false, false, false, true, true, 0, 0),
            "dirty flag scans");
        check(Mc264Keybinds.shouldScanLiveState(
            true, false, false, false, false, true, false, false, true, true, 0, 0),
            "custom KeyMapping subclass scans");
        check(Mc264Keybinds.shouldScanLiveState(
            true, false, false, false, false, false, true, false, false, true, 0, 0),
            "screenOpen transition scans");
        check(Mc264Keybinds.shouldScanLiveState(
            true, false, false, false, false, false, false, false, false, true, 0, 0),
            "inGame transition scans");
        check(!Mc264Keybinds.shouldScanLiveState(
            true, false, true, false, false, false, false, false, true, true, 0, 0),
            "GUI mod binding skips while in-game");
        check(Mc264Keybinds.shouldScanLiveState(
            true, false, true, false, false, false, true, true, false, false, 0, 0),
            "GUI mod binding scans while screenOpen");
        check(!Mc264Keybinds.shouldScanLiveState(
            true, false, false, true, false, false, false, false, true, true, 0, 0),
            "UNIVERSAL mod binding skips while in-game");
        check(Mc264Keybinds.shouldScanLiveState(
            true, false, false, true, false, false, false, false, false, false, 0, 0),
            "UNIVERSAL mod binding scans on title screen (!inGame)");
        check(!Mc264Keybinds.shouldScanLiveState(
            true, false, false, false, false, false, false, false, true, true, 1, 0),
            "modifier change skips when no mod binding has modMask");
        check(Mc264Keybinds.shouldScanLiveState(
            true, false, false, false, true, false, false, false, true, true, 1, 0),
            "modifier change scans when a mod binding has modMask");

        // 2. Bytecode invariant check on vanilla 26.4.1 KeyMapping / ToggleKeyMapping.
        verifyKeyMappingWriteSites();

        ClassLoader cl = Mc264KeybindsLiveStateTest.class.getClassLoader();
        if (cl.getResource("org/slf4j/Logger.class") == null
            || cl.getResource("com/mojang/util/UndashedUuid.class") == null) {
            System.out.println("[Mc264KeybindsLiveStateTest] SKIP bootstrapped KeyMapping checks on compile-only CP");
            System.out.println("[Mc264KeybindsLiveStateTest] PASS (" + checks + " checks)");
            return;
        }

        // 3. Bootstrapped 26.4.1 live-state transition checks.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Path.of("."), HostAbi.MC_26_4_1, true, false, false);
        try {
            var capsOffField = HostCoreRuntime.class.getDeclaredField("HF_ACTIVE_CAPS_MASK");
            capsOffField.setAccessible(true);
            long capsOff = capsOffField.getLong(null);
            rt.hostFrame().putInt(capsOff, (int) HostAbi.CAP_INPUT);
            rt.syncHooksMask();
            check(rt.isKeybindMirrorActive(), "CAP_INPUT enables keybind mirror");

            InputConstants.Key kA = InputConstants.Type.KEYBOARD.getOrCreate(4);
            InputConstants.Key kB = InputConstants.Type.KEYBOARD.getOrCreate(5);
            InputConstants.Key kC = InputConstants.Type.KEYBOARD.getOrCreate(6);
            KeyMapping vanilla = new KeyMapping("key.test3932.vanilla", InputConstants.Type.KEYBOARD, 4, KeyMapping.Category.MISC);
            ToggleKeyMapping toggle = new ToggleKeyMapping("key.test3932.toggle", 5, KeyMapping.Category.MISC, () -> true, false);
            KeyMapping modInGame = new KeyMapping("key.test3932.mod", InputConstants.Type.KEYBOARD, 6, KeyMapping.Category.MISC);
            KeyMapping.resetMapping();

            Mc264Keybinds.installSnapshotForTest(
                2L,
                new KeyMapping[] { vanilla, toggle, modInGame },
                new InputConstants.Key[] { kA, kB, kC },
                new int[] { -1, -1, McntDefs.KEYCTX_INGAME },
                new int[] { 0, 0, 0 });

            // Initial scan visits all 3, then 300 idle ticks visit 0.
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 3, "initial scan visits 3");
            check(!Mc264Keybinds.isLiveStateDirtyForTest(), "dirty cleared after initial publish");
            int idleVisits = 0;
            for (int i = 0; i < 300; i++) {
                idleVisits += Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0);
            }
            check(idleVisits == 0, "300 idle ticks visit 0 mappings (got " + idleVisits + ")");

            // Modifier change ignored when no modMask is set.
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 1, 0) == 0, "mod change skipped without modMask");

            // Vanilla setDown + hook scans once, then returns to 0.
            vanilla.setDown(true);
            Mc264Keybinds.onKeyMappingStateChanged();
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 3, "setDown triggers scan");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 0, "held key stays 0 visits");

            // ToggleKeyMapping toggle + hook scans once, then returns to 0.
            toggle.setDown(true);
            Mc264Keybinds.onKeyMappingStateChanged();
            check(toggle.isDown(), "toggle sticky down");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 3, "toggle triggers scan");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 0, "sticky toggle stays 0 visits");

            // Same-tick press + release on mod binding drains consumeClick().
            KeyMapping.click(kC);
            modInGame.setDown(true);
            modInGame.setDown(false);
            Mc264Keybinds.onKeyMappingStateChanged();
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 3, "click triggers scan");
            check(!modInGame.consumeClick(), "mod click was drained");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 0, "post-click idle skips");

            // Screen open/close transition scans once, then skips for INGAME-only bindings.
            check(Mc264Keybinds.syncLiveStateForTest(rt, true, false, 0, 0) == 3, "screen open triggers scan");
            check(Mc264Keybinds.syncLiveStateForTest(rt, true, false, 0, 0) == 0, "idle screen open skips INGAME-only");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 3, "screen close triggers scan");

            // Failed publish (CAP_INPUT cleared) keeps dirty=true and retries when restored.
            rt.hostFrame().putInt(capsOff, 0);
            rt.syncHooksMask();
            vanilla.setDown(false);
            Mc264Keybinds.onKeyMappingStateChanged();
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 3, "failed publish still scanned");
            check(Mc264Keybinds.isLiveStateDirtyForTest(), "failed publish keeps dirty=true for retry");
            rt.hostFrame().putInt(capsOff, (int) HostAbi.CAP_INPUT);
            rt.syncHooksMask();
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 3, "retry scans after cap restored");
            check(!Mc264Keybinds.isLiveStateDirtyForTest(), "retry clears dirty");

            // Bound MOUSE GUI binding skips in-game and polls while screenOpen (no native SDL call).
            InputConstants.Key m1 = InputConstants.Type.MOUSE.getOrCreate(1);
            KeyMapping modGui = new KeyMapping("key.test3932.gui", InputConstants.Type.MOUSE, 1, KeyMapping.Category.MISC);
            Mc264Keybinds.installSnapshotForTest(
                3L,
                new KeyMapping[] { modGui },
                new InputConstants.Key[] { m1 },
                new int[] { McntDefs.KEYCTX_GUI },
                new int[] { 1 });
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 1, "gui initial scan");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 0, "gui skips in-game");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 1, 0) == 1, "modMask change triggers scan");
            check(Mc264Keybinds.syncLiveStateForTest(rt, true, false, 1, 0) == 1, "gui scans on screen open");
            check(Mc264Keybinds.syncLiveStateForTest(rt, true, false, 1, 0) == 1, "gui keeps polling while screenOpen");

            // Unbound GUI binding skips even while screenOpen.
            Mc264Keybinds.installSnapshotForTest(
                4L,
                new KeyMapping[] { modGui },
                new InputConstants.Key[] { InputConstants.UNKNOWN },
                new int[] { McntDefs.KEYCTX_GUI },
                new int[] { 0 });
            check(Mc264Keybinds.syncLiveStateForTest(rt, true, false, 0, 0) == 1, "unbound gui initial scan");
            check(Mc264Keybinds.syncLiveStateForTest(rt, true, false, 0, 0) == 0, "unbound gui skips while screenOpen");

            // Custom KeyMapping subclass always scans.
            KeyMapping custom = new KeyMapping("key.test3932.custom", InputConstants.Type.KEYBOARD, 7, KeyMapping.Category.MISC) {};
            Mc264Keybinds.installSnapshotForTest(
                5L,
                new KeyMapping[] { custom },
                new InputConstants.Key[] { InputConstants.UNKNOWN },
                new int[] { -1 },
                new int[] { 0 });
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 1, "custom initial scan");
            check(Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0) == 1, "custom subclass always scans");

            // Remap / reload / reset hooks set dirty.
            Mc264Keybinds.installSnapshotForTest(
                6L,
                new KeyMapping[] { vanilla },
                new InputConstants.Key[] { kA },
                new int[] { -1 },
                new int[] { 0 });
            Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0);
            check(!Mc264Keybinds.isLiveStateDirtyForTest(), "clean before setKey");
            Mc264Keybinds.onKeyMappingSetKey(vanilla);
            check(Mc264Keybinds.isLiveStateDirtyForTest(), "onKeyMappingSetKey marks dirty");
            Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0);
            Mc264Keybinds.markDirty();
            check(Mc264Keybinds.isLiveStateDirtyForTest(), "markDirty marks dirty");
            Mc264Keybinds.syncLiveStateForTest(rt, false, true, 0, 0);
            Mc264Keybinds.onOptionsLoadTail(null);
            check(Mc264Keybinds.isLiveStateDirtyForTest(), "onOptionsLoadTail marks dirty");
            Mc264Keybinds.reset();
            check(Mc264Keybinds.isLiveStateDirtyForTest(), "reset marks dirty");
        } finally {
            Mc264Keybinds.reset();
            rt.shutdown();
        }

        System.out.println("[Mc264KeybindsLiveStateTest] PASS (" + checks + " checks)");
    }
}