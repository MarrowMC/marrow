package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;

/**
 * Regression tests for #4111: {@code GET /state} must report {@code marrow_screen_open: false}
 * and populate {@code screen_widgets} while a {@code MarrowScreen} is suspended for a vanilla
 * child screen opened via {@code Ui.open_vanilla_screen}.
 */
public final class Mc264AgentScreenWidgetsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws IOException {
        // 1. Pure checks (run on both slim 18-JAR MARROW_MC264_CP and full runtime CP).
        StringBuilder nullFalse = new StringBuilder();
        Mc264AgentDriver.appendScreenWidgets(nullFalse, null, false);
        check("[]".equals(nullFalse.toString()), "null screen with marrowScreenOpen=false -> []");

        StringBuilder nullTrue = new StringBuilder();
        Mc264AgentDriver.appendScreenWidgets(nullTrue, null, true);
        check("[]".equals(nullTrue.toString()), "null screen with marrowScreenOpen=true -> []");

        verifyOnClientTickUsesIsMarrowScreenOpen();

        // 2. Runtime checks (isolated so slim 18-JAR MARROW_MC264_CP never triggers Screen.<clinit>).
        ClassLoader cl = Mc264AgentScreenWidgetsTest.class.getClassLoader();
        if (cl.getResource("org/slf4j/Logger.class") == null
            || cl.getResource("com/mojang/logging/LogUtils.class") == null
            || cl.getResource("com/mojang/util/UndashedUuid.class") == null) {
            System.out.println("[Mc264AgentScreenWidgetsTest] PASS (" + checks
                + " pure checks; Screen/adapter runtime checks skipped on compile-only MARROW_MC264_CP)");
            return;
        }

        RuntimeChecks.run();
        System.out.println("[Mc264AgentScreenWidgetsTest] PASS (" + checks + " checks)");
    }

    private static void verifyOnClientTickUsesIsMarrowScreenOpen() throws IOException {
        byte[] bytes;
        try (InputStream in = Mc264AgentScreenWidgetsTest.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "Mc264Adapter.class available on classpath");
            if (in == null) {
                return;
            }
            bytes = in.readAllBytes();
        }
        ClassModel model = ClassFile.of().parse(bytes);
        MethodModel onClientTick = null;
        for (MethodModel m : model.methods()) {
            if ("onClientTick".equals(m.methodName().stringValue())) {
                onClientTick = m;
                break;
            }
        }
        check(onClientTick != null && onClientTick.code().isPresent(), "Mc264Adapter.onClientTick present");
        if (onClientTick == null || onClientTick.code().isEmpty()) {
            return;
        }

        int idx = 0;
        int lastIsOpen = -1;
        int lastRawField = -1;
        int lastAgentCall = -1;
        int flushCalls = 0;
        int publishCalls = 0;
        for (CodeElement el : onClientTick.code().get()) {
            if (el instanceof FieldInstruction fi
                && fi.opcode() == Opcode.GETFIELD
                && "com/marrow/mc264/Mc264Adapter".equals(fi.owner().asInternalName())
                && "marrowScreenOpen".equals(fi.name().stringValue())) {
                lastRawField = idx;
            } else if (el instanceof InvokeInstruction inv) {
                String owner = inv.owner().asInternalName();
                String name = inv.name().stringValue();
                if ("com/marrow/mc264/Mc264Adapter".equals(owner)
                    && "isMarrowScreenOpen".equals(name)
                    && "()Z".equals(inv.typeSymbol().descriptorString())) {
                    lastIsOpen = idx;
                } else if ("com/marrow/mc264/Mc264AgentDriver".equals(owner) && "flush".equals(name)) {
                    flushCalls++;
                    check(lastIsOpen > lastAgentCall && lastIsOpen > lastRawField,
                        "onClientTick passes isMarrowScreenOpen() (not raw marrowScreenOpen) to Mc264AgentDriver.flush");
                    lastAgentCall = idx;
                } else if ("com/marrow/mc264/Mc264AgentDriver".equals(owner) && "publishClientState".equals(name)) {
                    publishCalls++;
                    check(lastIsOpen > lastAgentCall && lastIsOpen > lastRawField,
                        "onClientTick passes isMarrowScreenOpen() (not raw marrowScreenOpen) to Mc264AgentDriver.publishClientState");
                    lastAgentCall = idx;
                }
            }
            idx++;
        }
        check(flushCalls == 1, "expected 1 Mc264AgentDriver.flush call in onClientTick, got " + flushCalls);
        check(publishCalls == 1, "expected 1 Mc264AgentDriver.publishClientState call in onClientTick, got " + publishCalls);
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code Screen.<clinit>}. */
    private static final class RuntimeChecks {
        private RuntimeChecks() {}

        private static final class DummyVanillaScreen extends Screen {
            DummyVanillaScreen() {
                super(null, null, Component.literal("Options"));
                addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> {})
                    .bounds(10, 20, 100, 20)
                    .build());
                Button hidden = Button.builder(Component.literal("Hidden"), b -> {})
                    .bounds(10, 50, 100, 20)
                    .build();
                hidden.setVisible(false);
                addRenderableWidget(hidden);
            }
        }

        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), Path.of("."), HostAbi.MC_26_4_1, true, false, false);
            Mc264Adapter ad = new Mc264Adapter(rt);
            Screen child = new DummyVanillaScreen();

            check(!ad.isMarrowScreenOpen() && !ad.isAnyMarrowScreenOpen(), "initially no MarrowScreen open");

            // Active MarrowScreen suppresses screen_widgets.
            ad.onMarrowScreenReplacedSync(null);
            check(ad.isMarrowScreenOpen() && ad.isAnyMarrowScreenOpen(), "MarrowScreen active after open");
            StringBuilder active = new StringBuilder();
            Mc264AgentDriver.appendScreenWidgets(active, child, ad.isMarrowScreenOpen());
            check("[]".equals(active.toString()), "active MarrowScreen yields empty screen_widgets");

            // Suspended for a vanilla child screen (e.g. Ui.open_vanilla_screen): isMarrowScreenOpen() is false
            // while isAnyMarrowScreenOpen() stays true so the parent MarrowScreen can resume.
            ad.beginSuspendForVanillaChild();
            check(ad.isSuspendedForVanillaChild(), "suspendedForVanillaChild is true");
            check(ad.isAnyMarrowScreenOpen(), "isAnyMarrowScreenOpen stays true while suspended");
            check(!ad.isMarrowScreenOpen(), "isMarrowScreenOpen is false while suspended for vanilla child");

            StringBuilder suspended = new StringBuilder();
            Mc264AgentDriver.appendScreenWidgets(suspended, child, ad.isMarrowScreenOpen());
            String json = suspended.toString();
            check(json.contains("\"key\":\"gui.done\""), "suspended vanilla child exposes gui.done key: " + json);
            check(json.contains("\"x\":10,\"y\":20,\"w\":100,\"h\":20,\"active\":true,\"visible\":true"),
                "suspended vanilla child exposes button bounds/state: " + json);
            check(!json.contains("Hidden"), "hidden widget omitted: " + json);

            StringBuilder rawField = new StringBuilder();
            Mc264AgentDriver.appendScreenWidgets(rawField, child, ad.isAnyMarrowScreenOpen());
            check("[]".equals(rawField.toString()), "raw isAnyMarrowScreenOpen would suppress widgets");

            // Returning to the parent MarrowScreen restores marrow_screen_open=true and suppresses widgets.
            ad.onMarrowScreenAdded();
            check(!ad.isSuspendedForVanillaChild(), "suspension cleared on resume");
            check(ad.isMarrowScreenOpen(), "isMarrowScreenOpen true after returning to MarrowScreen");
            StringBuilder resumed = new StringBuilder();
            Mc264AgentDriver.appendScreenWidgets(resumed, child, ad.isMarrowScreenOpen());
            check("[]".equals(resumed.toString()), "resumed MarrowScreen yields empty screen_widgets");

            // Abandoning a suspended MarrowScreen clears both flags.
            ad.beginSuspendForVanillaChild();
            ad.clearSuspendedMarrowScreen(null);
            check(!ad.isSuspendedForVanillaChild() && !ad.isMarrowScreenOpen() && !ad.isAnyMarrowScreenOpen(),
                "clearSuspendedMarrowScreen clears open and suspended flags");
        }
    }
}
