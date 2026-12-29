package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/**
 * Verifies {@link Mc264RenderAccelHooks} against real Minecraft {@code 26.4.1} bytecode
 * (including chained after {@link Mc264Hooks#patchClass}), checks every exported helper
 * signature, and validates {@code RenderAccelState} default-off and {@code CLOTIMG1} gating.
 */
public final class Mc264RenderAccelHooksTest {
    private static int checks;

    private Mc264RenderAccelHooksTest() {}

    private static void writeModTableClot(Path path, String[] ids, long[] hooks) throws Exception {
        java.io.ByteArrayOutputStream arena = new java.io.ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = arena.size();
            lens[i] = b.length;
            arena.write(b);
        }
        byte[] arenaBytes = arena.toByteArray();
        int mtOff = 320;
        int mtLen = ids.length * 32;
        int arenaOff = (mtOff + mtLen + 63) & ~63;
        int total = (arenaOff + arenaBytes.length + 63) & ~63;
        ByteBuffer img = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        img.put("CLOTIMG1".getBytes(StandardCharsets.US_ASCII));
        img.putInt(8, 1);
        img.putLong(16, total);
        img.putInt(24, ids.length);
        img.putInt(28, 10);
        // Section 0: SECT_MOD_TABLE
        img.putInt(64, mtOff >> 6);
        img.putInt(68, ids.length);
        img.putLong(72, mtLen);
        // Section 9: SECT_DATA_ARENA
        int aDir = 64 + 9 * 16;
        img.putInt(aDir, arenaOff >> 6);
        img.putInt(aDir + 4, arenaBytes.length);
        img.putLong(aDir + 8, arenaBytes.length);
        for (int i = 0; i < ids.length; i++) {
            int base = mtOff + i * 32;
            img.putInt(base, offs[i]);
            img.putShort(base + 4, (short) lens[i]);
            img.putLong(base + 24, hooks[i]);
        }
        System.arraycopy(arenaBytes, 0, img.array(), arenaOff, arenaBytes.length);
        Files.write(path, img.array());
    }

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
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "client.jar");
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static List<JarFile> openClasspathJars(Path primaryJar) throws IOException {
        List<JarFile> jars = new ArrayList<>();
        jars.add(new JarFile(primaryJar.toFile()));
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
                if (part.isBlank()) continue;
                Path p = Path.of(part.trim());
                if (Files.isRegularFile(p) && p.toString().endsWith(".jar") && !p.equals(primaryJar)) {
                    jars.add(new JarFile(p.toFile()));
                }
            }
        }
        return jars;
    }

    private static ClassHierarchyResolver resolverForJars(List<JarFile> jars) {
        ClassHierarchyResolver fromJars = ClassHierarchyResolver.ofResourceParsing((ClassDesc cd) -> {
            String desc = cd.descriptorString();
            if (!desc.startsWith("L") || !desc.endsWith(";")) {
                return null;
            }
            String entryName = desc.substring(1, desc.length() - 1) + ".class";
            for (JarFile jf : jars) {
                JarEntry e = jf.getJarEntry(entryName);
                if (e != null) {
                    try {
                        return jf.getInputStream(e);
                    } catch (IOException ex) {
                        return null;
                    }
                }
            }
            return null;
        });
        return ClassFileHooker.offlineResolver(fromJars.orElse(ClassHierarchyResolver.defaultResolver()));
    }

    private static Set<String> publicStaticMethods(Path classFile) throws IOException {
        ClassModel cm = ClassFile.of().parse(Files.readAllBytes(classFile));
        Set<String> out = new HashSet<>();
        for (MethodModel mm : cm.methods()) {
            if (mm.flags().has(AccessFlag.PUBLIC) && mm.flags().has(AccessFlag.STATIC)) {
                out.add(mm.methodName().stringValue() + mm.methodType().stringValue());
            }
        }
        return out;
    }

    private static void testDisjointOwnershipAndSideGating() {
        check(Mc264RenderAccelHooks.targetClasses(true).isEmpty(), "dedicated server has zero render accel targets");
        Set<String> cli = Mc264RenderAccelHooks.targetClasses(false);
        check(cli.size() >= 25, "expected at least 25 client render accel targets, got " + cli.size());
        check(!Mc264RenderAccelHooks.isTargetClass(Mc264RenderAccelHooks.CLS_VK_CMD_ENCODER, true),
            "server rejects VulkanCommandEncoder");
        check(Mc264RenderAccelHooks.patchClass(Mc264RenderAccelHooks.CLS_VK_CMD_ENCODER, new byte[0], true, null) == null,
            "server patchClass returns null");

        // Verify disjoint ownership with parallel builders.
        for (String forbidden : List.of(
            "net/minecraft/client/renderer/extract/LevelExtractor",
            "net/minecraft/client/renderer/chunk/SectionCompiler",
            "com/mojang/blaze3d/vertex/SectionBufferBuilder",
            "net/minecraft/client/renderer/texture/TextureAtlas",
            "net/minecraft/client/gui/render/GuiRenderer"
        )) {
            check(!cli.contains(forbidden), "must not target " + forbidden);
        }
        for (ClassFileHooker.Hook h : Mc264RenderAccelHooks.hooksFor(Mc264RenderAccelHooks.CLS_GAME_RENDERER, false)) {
            check("render".equals(h.methodName()) || "render3dHud".equals(h.methodName()),
                "GameRenderer hook restricted to render/render3dHud, got " + h.methodName());
        }
        Set<String> allowedLr = Set.of(
            "addMainPass", "lambda$addMainPass$0", "addCloudsPass", "lambda$addCloudsPass$0",
            "getImprovedFogTextures", "addSkyPass", "lambda$addSkyPass$0", "blitSky");
        for (ClassFileHooker.Hook h : Mc264RenderAccelHooks.hooksFor(Mc264RenderAccelHooks.CLS_LEVEL_RENDERER, false)) {
            check(allowedLr.contains(h.methodName()),
                "LevelRenderer hook outside owned methods: " + h.methodName());
        }
    }

    private static void testExportedSignaturesAndState() throws Exception {
        Path base = Path.of("host", "build", "core-classes-agent");
        Path stateCls = base.resolve("com/marrow/mc264/RenderAccelState.class");
        Path vkCls = base.resolve("com/marrow/mc264/RenderpearlVulkanAccel.class");
        Path frCls = base.resolve("com/marrow/mc264/RenderpearlFrameAccel.class");
        if (!Files.isRegularFile(stateCls) || !Files.isRegularFile(vkCls) || !Files.isRegularFile(frCls)) {
            return;
        }
        Map<String, Set<String>> exports = new HashMap<>();
        exports.put(Mc264RenderAccelHooks.STATE, publicStaticMethods(stateCls));
        exports.put(Mc264RenderAccelHooks.VK_ACCEL, publicStaticMethods(vkCls));
        exports.put(Mc264RenderAccelHooks.FRAME_ACCEL, publicStaticMethods(frCls));

        for (String target : Mc264RenderAccelHooks.targetClasses(false)) {
            for (ClassFileHooker.Hook h : Mc264RenderAccelHooks.hooksFor(target, false)) {
                Set<String> set = exports.get(h.targetOwner());
                String sig = h.targetName() + h.targetDesc();
                check(set != null && set.contains(sig),
                    h.targetOwner() + " exports public static " + sig);
            }
        }
        // Custom CodeTransform entrypoints.
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains("shouldDeferTransientCmdBuf()Z"),
            "exports shouldDeferTransientCmdBuf");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "allocLazyTransientCmdBuf(Lcom/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder;)Lorg/lwjgl/vulkan/VkCommandBuffer;"),
            "exports allocLazyTransientCmdBuf");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "takePendingTransientCmdBuf()Lorg/lwjgl/vulkan/VkCommandBuffer;"),
            "exports takePendingTransientCmdBuf");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "pollSubmitSemaphore(Lcom/mojang/renderpearl/backend/vulkan/VulkanDevice;JJ)J"),
            "exports pollSubmitSemaphore");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "repushFeUniforms(Ljava/util/HashMap;Lcom/mojang/renderpearl/frontend/FrontendRenderPipeline;"
                + "Lcom/mojang/renderpearl/backend/api/RenderPassBackend;)V"),
            "exports repushFeUniforms");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "acquireMovingBlockRenderer(ZZLnet/minecraft/client/color/block/BlockColors;)"
                + "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;"),
            "exports acquireMovingBlockRenderer");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "onDeviceInitTail(Lcom/mojang/renderpearl/backend/vulkan/VulkanDevice;)V"),
            "exports onDeviceInitTail");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains("queryMemoryInfo([J)Z"),
            "exports queryMemoryInfo");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains("onEmptyTransientSkipped()V"),
            "exports onEmptyTransientSkipped");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "extractAttachmentTextures(Ljava/util/List;)Ljava/util/List;"),
            "exports extractAttachmentTextures");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains("isFastParticlesEnabled()Z"),
            "exports isFastParticlesEnabled");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "buildQuadParticleLayer(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;"
                + "Lcom/mojang/blaze3d/vertex/VertexConsumer;[F[II)Z"),
            "exports buildQuadParticleLayer");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "tryRenderRotatedQuad(Lcom/mojang/blaze3d/vertex/VertexConsumer;FFFFFFFFFFFFII)Z"),
            "exports tryRenderRotatedQuad");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "tryBuildCloudMesh(Lnet/minecraft/client/renderer/CloudRenderer$TextureData;"
                + "Ljava/lang/Enum;Ljava/nio/ByteBuffer;IIZI)Z"),
            "exports tryBuildCloudMesh");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains("onCloudRendererClose()V"),
            "exports onCloudRendererClose");

        // Ensure RenderpearlFrameAccel has zero Vulkan backend or LWJGL Vulkan references.
        String frBytesAscii = new String(Files.readAllBytes(frCls), StandardCharsets.ISO_8859_1);
        check(!frBytesAscii.contains("org/lwjgl/vulkan") && !frBytesAscii.contains("backend/vulkan"),
            "RenderpearlFrameAccel stays backend-agnostic (zero Vulkan references)");

        // Validate RenderAccelState default-off, syncFromHooksMask, and CLOTIMG1 header scan.
        Class<?> ras = Class.forName("com.marrow.mc264.RenderAccelState");
        Field sd = ras.getField("stateDedup");
        Field force = ras.getField("FORCE");
        if (!force.getBoolean(null)) {
            check(!sd.getBoolean(null), "stateDedup defaults to false on bare Marrow");
        }
        Method sync = ras.getMethod("syncFromHooksMask", long.class);
        sync.invoke(null, HostAbi.HOOK_STATE_DEDUP);
        check(sd.getBoolean(null), "syncFromHooksMask enables stateDedup on bit 44");
        sync.invoke(null, 0L);
        if (!force.getBoolean(null)) {
            check(!sd.getBoolean(null), "syncFromHooksMask disables stateDedup when bit 44 cleared");
        }

        Method clotCheck = ras.getMethod("clotDeclaresHook", Path.class, long.class);
        Path tmp = Files.createTempFile("marrow-accel-clot-", ".clot");
        try {
            // 320-byte header+dir + 64-byte aligned SECT_MOD_TABLE (1 mod = 32 B + 32 B pad).
            ByteBuffer img = ByteBuffer.allocate(384).order(ByteOrder.LITTLE_ENDIAN);
            img.put("CLOTIMG1".getBytes(StandardCharsets.US_ASCII));
            img.putInt(8, 1);       // version
            img.putLong(16, 384L);  // total bytes (64-byte aligned)
            img.putInt(24, 1);      // mod_count
            img.putInt(28, 10);     // sect_count
            img.putInt(64, 5);      // off_g = 320 >> 6 = 5
            img.putInt(68, 1);      // elem_count = 1
            img.putLong(72, 32L);   // byte_len = 32
            img.putLong(320 + 24, 1L << 4); // unrelated hook bit
            Files.write(tmp, img.array());
            check(Boolean.FALSE.equals(clotCheck.invoke(null, tmp, HostAbi.HOOK_STATE_DEDUP)),
                "clotDeclaresHook false when bit 44 absent");

            img.putLong(320 + 24, HostAbi.HOOK_STATE_DEDUP | 1L);
            Files.write(tmp, img.array());
            check(Boolean.TRUE.equals(clotCheck.invoke(null, tmp, HostAbi.HOOK_STATE_DEDUP)),
                "clotDeclaresHook true when bit 44 present");
        } finally {
            Files.deleteIfExists(tmp);
        }

        Method summary = ras.getMethod("statsSummary");
        String s = (String) summary.invoke(null);
        check(s != null && s.contains("barriers(") && s.contains("asyncPresent(")
            && s.contains("particles(") && s.contains("cloudMeshFast="),
            "statsSummary contains expected fields: " + s);

        // Vessel #17: PerfAccelConfig suppresses disabled Vessel perf hook bits (40..44) while
        // preserving hooks declared by non-Vessel mods and honoring -Dmarrow.accel.force=true.
        long allPerf = PerfAccelConfig.PERF_HOOKS_MASK;
        long terrainBits = HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW;
        long prevBridge = com.marrow.bridge.MarrowBridge.activeHooksMask;
        Path vesselClot = Files.createTempFile("marrow-vessel-clot-", ".clot");
        Path mixedClot = Files.createTempFile("marrow-mixed-clot-", ".clot");
        try {
            PerfAccelConfig.resetFromSystemProperties();
            check(PerfAccelConfig.disabledVesselHooksMask() == 0L, "v17: default disabled mask is 0");

            // Master off and profiles.
            PerfAccelConfig.applyConfig("vessel.enabled", "false");
            check(PerfAccelConfig.disabledVesselHooksMask() == allPerf, "v17: vessel.enabled=false disables all 5 bits");
            PerfAccelConfig.applyConfig("vessel.enabled", "");
            for (String prof : new String[] { "vanilla_parity", "off", "safe_mode", "safe", " VANILLA_PARITY " }) {
                PerfAccelConfig.applyConfig("vessel.profile", prof);
                check(PerfAccelConfig.disabledVesselHooksMask() == allPerf, "v17: profile " + prof + " disables all 5 bits");
            }
            // vessel.enabled=true + vanilla_parity keeps preset off unless a module is explicitly enabled.
            PerfAccelConfig.applyConfig("vessel.profile", "vanilla_parity");
            PerfAccelConfig.applyConfig("vessel.enabled", "true");
            check(PerfAccelConfig.disabledVesselHooksMask() == allPerf, "v17: enabled=true + vanilla_parity stays off");
            PerfAccelConfig.applyConfig("vessel.entity_cull_bfs", "true");
            check(PerfAccelConfig.disabledVesselHooksMask() == (allPerf & ~HostAbi.HOOK_ENTITY_CULL),
                "v17: explicit entity_cull_bfs=true overrides vanilla_parity when enabled=true");

            // low_memory disables only HUD cache.
            PerfAccelConfig.resetFromSystemProperties();
            PerfAccelConfig.applyConfig("vessel.profile", "low_memory");
            check(PerfAccelConfig.disabledVesselHooksMask() == HostAbi.HOOK_HUD_CACHE,
                "v17: low_memory disables only HOOK_HUD_CACHE");

            // Individual module toggles and aliases.
            PerfAccelConfig.resetFromSystemProperties();
            PerfAccelConfig.applyConfig("vessel.entity_cull_bfs", "false");
            check(PerfAccelConfig.disabledVesselHooksMask() == HostAbi.HOOK_ENTITY_CULL,
                "v17: entity_cull_bfs=false disables only HOOK_ENTITY_CULL");
            PerfAccelConfig.applyConfig("vessel.terrain_region_arena", "false");
            check(PerfAccelConfig.disabledVesselHooksMask() == (HostAbi.HOOK_ENTITY_CULL | terrainBits),
                "v17: terrain_region_arena=false disables terrain rebuild+draw");
            PerfAccelConfig.applyConfig("vessel.perf_batch", "false");
            PerfAccelConfig.applyConfig("vessel.hud_cache", "false");
            check(PerfAccelConfig.disabledVesselHooksMask() == allPerf, "v17: all 4 module toggles off == allPerf");

            // CLOTIMG1 with SECT_DATA_ARENA: Vessel-only vs Vessel + third-party mod sharing HOOK_ENTITY_CULL.
            writeModTableClot(vesselClot,
                new String[] { "entitycull", "perf-batch", "perf-terrain", "hudcache" },
                new long[] { HostAbi.HOOK_ENTITY_CULL, HostAbi.HOOK_STATE_DEDUP, terrainBits, HostAbi.HOOK_HUD_CACHE });
            writeModTableClot(mixedClot,
                new String[] { "entitycull", "perf-batch", "othercull" },
                new long[] { HostAbi.HOOK_ENTITY_CULL, HostAbi.HOOK_STATE_DEDUP, HostAbi.HOOK_ENTITY_CULL });
            check(PerfAccelConfig.scanNonVesselPerfHooks(vesselClot) == 0L, "v17: vessel-only clot has 0 non-vessel bits");
            check(PerfAccelConfig.scanNonVesselPerfHooks(mixedClot) == HostAbi.HOOK_ENTITY_CULL,
                "v17: mixed clot preserves othercull HOOK_ENTITY_CULL");
            check(PerfAccelConfig.clotDeclaresEffectiveHook(vesselClot, HostAbi.HOOK_ENTITY_CULL, 0L),
                "v17: vessel clot active when not disabled");
            check(!PerfAccelConfig.clotDeclaresEffectiveHook(vesselClot, HostAbi.HOOK_ENTITY_CULL, allPerf),
                "v17: vessel clot suppressed when disabled");
            check(PerfAccelConfig.clotDeclaresEffectiveHook(mixedClot, HostAbi.HOOK_ENTITY_CULL, allPerf),
                "v17: mixed clot keeps HOOK_ENTITY_CULL for othercull");
            check(!PerfAccelConfig.clotDeclaresEffectiveHook(mixedClot, HostAbi.HOOK_STATE_DEDUP, allPerf),
                "v17: mixed clot still suppresses perf-batch HOOK_STATE_DEDUP");
            check(PerfAccelConfig.filterHooksMask(allPerf | HostAbi.HOOK_CLIENT_TICK, allPerf, HostAbi.HOOK_ENTITY_CULL)
                    == (HostAbi.HOOK_ENTITY_CULL | HostAbi.HOOK_CLIENT_TICK),
                "v17: filterHooksMask preserves non-vessel perf bit and non-perf bits");

            // RenderAccelState.pollBridgeMask reflects live config changes (unless FORCE).
            Method poll = ras.getMethod("pollBridgeMask");
            PerfAccelConfig.resetFromSystemProperties();
            com.marrow.bridge.MarrowBridge.activeHooksMask = HostAbi.HOOK_STATE_DEDUP;
            poll.invoke(null);
            check(sd.getBoolean(null), "v17: pollBridgeMask enables stateDedup when active");
            PerfAccelConfig.applyConfig("vessel.enabled", "false");
            poll.invoke(null);
            if (!force.getBoolean(null)) {
                check(!sd.getBoolean(null), "v17: pollBridgeMask disables stateDedup when vessel.enabled=false");
            }
            PerfAccelConfig.resetFromSystemProperties();
            poll.invoke(null);
            check(sd.getBoolean(null), "v17: pollBridgeMask re-enables stateDedup when cleared");

            // #3046: negative/positive early-hook cache, path deduplication, and reload invalidation.
            Method earlyReq = ras.getMethod("isEarlyHookRequested", long.class);
            Method scanCount = ras.getMethod("earlyClotScanCountForTest");
            Method invalidate = ras.getMethod("invalidateEarlyHookCache");
            String prevProp = System.getProperty("marrow.clot");
            String prevMounted = Mc264RenderAccelHooks.clotPaths();
            try {
                com.marrow.bridge.MarrowBridge.activeHooksMask = HostAbi.HOOK_TERRAIN_DRAW;
                String vp = vesselClot.toAbsolutePath().toString();
                System.setProperty("marrow.clot", vp + java.io.File.pathSeparator + vp);
                Mc264RenderAccelHooks.setClotPaths(vp);
                invalidate.invoke(null);
                long c0 = (long) scanCount.invoke(null);
                check(!(boolean) earlyReq.invoke(null, HostAbi.HOOK_WORLD_GBUFFER), "#3046: negative miss false");
                check((long) scanCount.invoke(null) == c0 + 1L, "#3046: duplicate paths scanned once");
                for (int k = 0; k < 16; k++) {
                    check(!(boolean) earlyReq.invoke(null, HostAbi.HOOK_WORLD_GBUFFER), "#3046: cached false");
                }
                check((long) scanCount.invoke(null) == c0 + 1L, "#3046: repeated negative calls do 0 scans");

                // Overwrite the .clot in place to add HOOK_WORLD_GBUFFER; bumping generation invalidates.
                writeModTableClot(vesselClot, new String[] { "gbufmod" }, new long[] { HostAbi.HOOK_WORLD_GBUFFER });
                Mc264RenderAccelHooks.bumpClotPathsGeneration();
                check((boolean) earlyReq.invoke(null, HostAbi.HOOK_WORLD_GBUFFER), "#3046: reload sees gbuffer on");
                check((long) scanCount.invoke(null) == c0 + 2L, "#3046: rescanned once after bump");
                check((boolean) earlyReq.invoke(null, HostAbi.HOOK_WORLD_GBUFFER), "#3046: cached true");
                check((long) scanCount.invoke(null) == c0 + 2L, "#3046: positive hit does 0 scans");

                // Switch back to no G-buffer and invalidate via setClotPaths.
                writeModTableClot(vesselClot, new String[] { "perf-terrain" }, new long[] { HostAbi.HOOK_TERRAIN_DRAW });
                Mc264RenderAccelHooks.setClotPaths(vp);
                check(!(boolean) earlyReq.invoke(null, HostAbi.HOOK_WORLD_GBUFFER), "#3046: reload sees gbuffer off");
                check((long) scanCount.invoke(null) == c0 + 3L, "#3046: rescanned once after setClotPaths");

                // Changing marrow.clot property alone also invalidates.
                System.setProperty("marrow.clot", mixedClot.toAbsolutePath().toString());
                Mc264RenderAccelHooks.setClotPaths(null);
                check(!(boolean) earlyReq.invoke(null, HostAbi.HOOK_WORLD_GBUFFER), "#3046: mixed clot false");
            } finally {
                if (prevProp != null) System.setProperty("marrow.clot", prevProp);
                else System.clearProperty("marrow.clot");
                Mc264RenderAccelHooks.setClotPaths(prevMounted);
                invalidate.invoke(null);
            }
        } finally {
            PerfAccelConfig.resetFromSystemProperties();
            com.marrow.bridge.MarrowBridge.activeHooksMask = prevBridge;
            sync.invoke(null, 0L);
            Files.deleteIfExists(vesselClot);
            Files.deleteIfExists(mixedClot);
        }
    }

    private static void testMissingSubmitIndex() {
        String name = Mc264RenderAccelHooks.CLS_VK_CMD_ENCODER;
        byte[] raw = ClassFile.of().build(ClassDesc.ofInternalName(name), builder -> {});
        try {
            Mc264RenderAccelHooks.patchVulkanCommandEncoderAccess(raw, ClassHierarchyResolver.defaultResolver());
            throw new AssertionError("accepted encoder without currentSubmitIndex");
        } catch (IllegalStateException failure) {
            check(failure.getMessage().contains("currentSubmitIndex:J"), "missing submit index fails closed");
        }
        byte[] staticFieldRaw = ClassFile.of().build(ClassDesc.ofInternalName(name), builder ->
            builder.withField("currentSubmitIndex", java.lang.constant.ConstantDescs.CD_long,
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC));
        try {
            Mc264RenderAccelHooks.patchVulkanCommandEncoderAccess(
                staticFieldRaw, ClassHierarchyResolver.defaultResolver());
            throw new AssertionError("accepted static currentSubmitIndex");
        } catch (IllegalStateException failure) {
            check(failure.getMessage().contains("currentSubmitIndex:J"), "static submit index fails closed");
        }
        byte[] instanceFieldRaw = ClassFile.of().build(ClassDesc.ofInternalName(name), builder ->
            builder.withField("currentSubmitIndex", java.lang.constant.ConstantDescs.CD_long,
                ClassFile.ACC_PRIVATE));
        byte[] once = Mc264RenderAccelHooks.patchVulkanCommandEncoderAccess(
            instanceFieldRaw, ClassHierarchyResolver.defaultResolver());
        check(once != null && once.length > 0, "first access patch returns bytes");
        byte[] twice = Mc264RenderAccelHooks.patchVulkanCommandEncoderAccess(
            once, ClassHierarchyResolver.defaultResolver());
        check(twice == null, "retransforming already-patched encoder returns null");
    }

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors();
        testMissingSubmitIndex();
        testDisjointOwnershipAndSideGating();
        testExportedSignaturesAndState();

        Path jarPath = findMc264Jar();
        int verified = 0;
        int chained = 0;
        if (jarPath != null) {
            List<JarFile> jars = openClasspathJars(jarPath);
            try {
                JarFile clientJar = jars.get(0);
                ClassHierarchyResolver resolver = resolverForJars(jars);
                boolean hasFullCp = jars.size() > 1;
                for (String internal : Mc264RenderAccelHooks.targetClasses(false)) {
                    JarEntry entry = clientJar.getJarEntry(internal + ".class");
                    check(entry != null, "26.4.1 JAR contains " + internal);
                    byte[] raw;
                    try (InputStream in = clientJar.getInputStream(entry)) {
                        raw = in.readAllBytes();
                    }
                    // 1. Standalone patch + verify.
                    byte[] patched = Mc264RenderAccelHooks.patchClass(internal, raw, false, resolver);
                    check(patched != null && patched.length > 0, "patched " + internal);
                    if (internal.equals(Mc264RenderAccelHooks.CLS_VK_CMD_ENCODER)) {
                        ClassModel model = ClassFile.of().parse(patched);
                        check(model.interfaces().stream().anyMatch(i -> i.asInternalName().equals(
                            "com/marrow/hostcore/Mc264RenderAccelHooks$VkEncoderAccess")), "VkEncoderAccess");
                        check(model.methods().stream().anyMatch(m -> m.methodName().equalsString("marrow$currentSubmitIndex")
                            && m.methodType().equalsString("()J") && m.flags().has(AccessFlag.PUBLIC)
                            && !m.flags().has(AccessFlag.STATIC)), "public marrow$currentSubmitIndex()J");
                    }
                    if (Mc264RenderAccelHooks.CLS_BUFFER_BUILDER.equals(internal)) {
                        ClassModel bbModel = ClassFile.of().parse(patched);
                        boolean hasIface = bbModel.interfaces().stream()
                            .anyMatch(ce -> Mc264RenderAccelHooks.IFACE_BUFFER_BUILDER_ACCESS.equals(ce.asInternalName()));
                        check(hasIface, "patched BufferBuilder implements MarrowBufferBuilderAccess");
                        long reserveCount = bbModel.methods().stream()
                            .filter(mm -> "marrow$reserveBulkVertices".equals(mm.methodName().stringValue())
                                && "(Ljava/lang/Object;II)J".equals(mm.methodType().stringValue()))
                            .count();
                        check(reserveCount == 1, "patched BufferBuilder defines marrow$reserveBulkVertices once");
                        byte[] repatched = Mc264RenderAccelHooks.patchClass(internal, patched, false, resolver);
                        check(repatched == null, "repatching BufferBuilder returns null (idempotent)");
                    }
                    if (Mc264RenderAccelHooks.CLS_QUAD_PARTICLE_STATE.equals(internal)) {
                        byte[] repatched = Mc264RenderAccelHooks.patchClass(internal, patched, false, resolver);
                        check(repatched == null, "repatching QuadParticleRenderState returns null (idempotent)");
                        ClassModel qModel = ClassFile.of().parse(patched);
                        long buildLayerHooks = qModel.methods().stream()
                            .filter(mm -> "buildLayer".equals(mm.methodName().stringValue()) && mm.code().isPresent())
                            .flatMap(mm -> mm.code().get().elementList().stream())
                            .filter(ce -> ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                && "buildQuadParticleLayer".equals(inv.name().stringValue()))
                            .count();
                        check(buildLayerHooks == 1, "patched QuadParticleRenderState.buildLayer injects fast path once");
                        long renderQuadHooks = qModel.methods().stream()
                            .filter(mm -> "renderRotatedQuad".equals(mm.methodName().stringValue()) && mm.code().isPresent())
                            .flatMap(mm -> mm.code().get().elementList().stream())
                            .filter(ce -> ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                && "tryRenderRotatedQuad".equals(inv.name().stringValue()))
                            .count();
                        check(renderQuadHooks == 1, "patched QuadParticleRenderState.renderRotatedQuad injects hook once");

                        // Anchor-check QuadParticleRenderState$Storage nestmate fields accessed by buildLayer fast path.
                        String storageInternal = Mc264RenderAccelHooks.CLS_QUAD_PARTICLE_STATE + "$Storage";
                        JarEntry storageEntry = clientJar.getJarEntry(storageInternal + ".class");
                        check(storageEntry != null, "26.4.1 JAR contains " + storageInternal);
                        byte[] storageRaw;
                        try (InputStream sin = clientJar.getInputStream(storageEntry)) {
                            storageRaw = sin.readAllBytes();
                        }
                        ClassModel storageModel = ClassFile.of().parse(storageRaw);
                        boolean nestHostOk = storageModel.findAttribute(java.lang.classfile.Attributes.nestHost())
                            .map(nh -> Mc264RenderAccelHooks.CLS_QUAD_PARTICLE_STATE.equals(nh.nestHost().asInternalName()))
                            .orElse(false);
                        check(nestHostOk, "QuadParticleRenderState$Storage NestHost is QuadParticleRenderState");
                        boolean hasFloats = storageModel.fields().stream().anyMatch(fm ->
                            "floatValues".equals(fm.fieldName().stringValue())
                                && "[F".equals(fm.fieldType().stringValue())
                                && (fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0);
                        boolean hasInts = storageModel.fields().stream().anyMatch(fm ->
                            "intValues".equals(fm.fieldName().stringValue())
                                && "[I".equals(fm.fieldType().stringValue())
                                && (fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0);
                        boolean hasIdx = storageModel.fields().stream().anyMatch(fm ->
                            "currentParticleIndex".equals(fm.fieldName().stringValue())
                                && "I".equals(fm.fieldType().stringValue())
                                && (fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0);
                        check(hasFloats, "QuadParticleRenderState$Storage has instance field floatValues:[F");
                        check(hasInts, "QuadParticleRenderState$Storage has instance field intValues:[I");
                        check(hasIdx, "QuadParticleRenderState$Storage has instance field currentParticleIndex:I");
                    }
                    if (Mc264RenderAccelHooks.CLS_CLOUD_RENDERER.equals(internal)) {
                        byte[] repatched = Mc264RenderAccelHooks.patchClass(internal, patched, false, resolver);
                        check(repatched == null, "repatching CloudRenderer returns null (idempotent)");
                    }
                    List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
                    if (hasFullCp) {
                        check(errs.isEmpty(), "ClassFile.verify errors in " + internal + ": " + errs);
                    } else {
                        Set<String> baseline = new HashSet<>();
                        for (VerifyError e : ClassFileHooker.verify(raw, resolver)) {
                            baseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                        }
                        List<VerifyError> newErrs = errs.stream()
                            .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                            .toList();
                        check(newErrs.isEmpty(), "ClassFile.verify introduced errors in " + internal + ": " + newErrs);
                    }
                    // 2. Chained after Mc264Hooks.patchClass when shared.
                    if (Mc264Hooks.isTargetClass(internal, false)) {
                        byte[] core = Mc264Hooks.patchClass(internal, raw, false, resolver);
                        check(core != null && core.length > 0, "Mc264Hooks patched shared " + internal);
                        byte[] both = Mc264RenderAccelHooks.patchClass(internal, core, false, resolver);
                        check(both != null && both.length > 0, "chained patch " + internal);
                        List<VerifyError> bothErrs = ClassFileHooker.verify(both, resolver);
                        if (hasFullCp) {
                            check(bothErrs.isEmpty(), "chained ClassFile.verify errors in " + internal + ": " + bothErrs);
                        } else {
                            Set<String> baseline = new HashSet<>();
                            for (VerifyError e : ClassFileHooker.verify(core, resolver)) {
                                baseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                            }
                            List<VerifyError> newErrs = bothErrs.stream()
                                .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                                .toList();
                            check(newErrs.isEmpty(), "chained ClassFile.verify introduced errors in " + internal + ": " + newErrs);
                        }
                        chained++;
                    }
                    verified++;
                }
                check(chained >= 1, "expected at least 1 shared class chained with Mc264Hooks (GameRenderer)");
            } finally {
                for (JarFile jf : jars) {
                    try {
                        jf.close();
                    } catch (IOException ignored) {
                        // Best-effort close.
                    }
                }
            }
        }
        System.out.println("[Mc264RenderAccelHooksTest] PASS (" + checks
            + " checks, real264ClassesVerified=" + verified + ", chained=" + chained + ")");
    }
}
