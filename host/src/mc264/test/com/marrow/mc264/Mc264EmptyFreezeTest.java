package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/** Unit tests for {@link Mc264Adapter#registerLoadedContent()} lazy declaration dispatch (#3856). */
public final class Mc264EmptyFreezeTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        // Pure bitmask checks (always run on 18-JAR compile-only CP).
        check(!Mc264Adapter.shouldRunStatefulDecl(false, 0, 1 << 5), "empty + untouched -> skip");
        check(Mc264Adapter.shouldRunStatefulDecl(true, 0, 1 << 5), "non-empty + untouched -> run");
        check(Mc264Adapter.shouldRunStatefulDecl(false, 1 << 5, 1 << 5), "empty + touched -> run to clear");
        check(!Mc264Adapter.shouldRunStatefulDecl(false, 1 << 4, 1 << 5), "empty + other bit -> skip");
        check(Mc264Adapter.shouldRunStatefulDecl(false, Mc264Adapter.DECL_ALL, 1 << 12), "DECL_ALL covers top bit");

        if (Mc264EmptyFreezeTest.class.getClassLoader().getResource("org/slf4j/Logger.class") == null
            || Mc264EmptyFreezeTest.class.getClassLoader().getResource("com/mojang/util/UndashedUuid.class") == null) {
            System.out.println("[Mc264EmptyFreezeTest] SKIP bootstrapped freeze checks on compile-only CP");
            System.out.println("[Mc264EmptyFreezeTest] PASS (" + checks + " checks)");
            return;
        }

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClassLoadingMXBean clx = ManagementFactory.getClassLoadingMXBean();
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Path.of("."), HostAbi.MC_26_4_1, true, false, false);
        Mc264Adapter ad = new Mc264Adapter(rt);
        check(!rt.ensureContentLoaded() && !rt.hasMountedMods() && !rt.hasRegistrationDefs(), "pristine empty runtime");
        check(Mc264Adapter.touchedDeclMaskForTest() == 0, "pristine touchedDeclMask == 0");

        // 1. Empty first freeze loads zero declaration-handler classes and is idempotent.
        long c0 = clx.getTotalLoadedClassCount();
        check(ad.registerLoadedContent() == 0, "empty first freeze returns 0");
        long dc = clx.getTotalLoadedClassCount() - c0;
        check(dc == 0L, "empty first freeze loads 0 classes (got " + dc + ")");
        check(Mc264Adapter.touchedDeclMaskForTest() == 0, "empty freeze leaves touchedDeclMask == 0");
        check(ad.registerLoadedContent() == 0, "repeat freeze returns 0");

        // 2. Populated virtual-pack data override after resetForFullRegistryRebuild marks aliases touched,
        //    and swapping back to empty clears touchedDeclMask back to 0.
        ad.resetForFullRegistryRebuild();
        check(Mc264Adapter.touchedDeclMaskForTest() == Mc264Adapter.DECL_ALL,
            "resetForFullRegistryRebuild sets DECL_ALL so prior static state clears");
        rt.getVirtualPack().putDevDataOverride(
            "data/demo/recipe/torch.json", "{}".getBytes(StandardCharsets.UTF_8));
        check(ad.registerLoadedContent() == 0, "populated vpack freeze succeeds");
        check(Mc264Adapter.touchedDeclMaskForTest() != 0, "vpack data marks alias handler touched");

        rt.getVirtualPack().clearDevDataOverrides();
        ad.resetForFullRegistryRebuild();
        check(ad.registerLoadedContent() == 0, "swap back to empty succeeds");
        check(Mc264Adapter.touchedDeclMaskForTest() == 0, "swap back to empty clears touchedDeclMask");

        System.out.println("[Mc264EmptyFreezeTest] PASS (" + checks + " checks)");
    }
}