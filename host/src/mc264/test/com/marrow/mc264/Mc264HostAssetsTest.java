package com.marrow.mc264;

/** Unit tests for {@link Mc264HostAssets} locale reload coalescing (#3476). */
public final class Mc264HostAssetsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    /** Minimal state-machine driver mirroring {@link Mc264HostAssets}'s locale sync transitions. */
    private static final class LocaleSim {
        Object lastLang;
        Object lastReloadLang;
        String lastCode;
        boolean dirty = true;
        int builds;
        boolean failNextPublish;

        void tick(Object lang, String code, boolean reloadPending) {
            sync(lang, code, false, reloadPending);
        }

        void reloadFinished(Object lang, String code) {
            if (Mc264HostAssets.shouldMarkLocaleDirtyOnReload(
                lang, code, dirty, lastLang, lastCode, lastReloadLang
            )) {
                dirty = true;
            } else {
                lastReloadLang = lang;
            }
            sync(lang, code, true, false);
        }

        private void sync(Object lang, String code, boolean fromReload, boolean reloadPending) {
            if (!Mc264HostAssets.shouldPublishLocale(
                fromReload, reloadPending, dirty, lang, lastLang, code, lastCode
            )) {
                return;
            }
            builds++;
            if (failNextPublish) {
                failNextPublish = false;
                return;
            }
            lastLang = lang;
            lastCode = code;
            dirty = false;
            if (fromReload) {
                lastReloadLang = lang;
            }
        }
    }

    public static void main(String[] args) {
        Object l1 = new Object();
        Object l2 = new Object();
        Object l3 = new Object();
        Object l4 = new Object();

        // 1. Initially empty snapshot: deferred while overlay active, published once on completion.
        LocaleSim s = new LocaleSim();
        s.tick(l1, "en_us", true);
        check(s.builds == 0, "initial tick deferred while reload overlay active");
        s.reloadFinished(l1, "en_us");
        check(s.builds == 1, "initial reload publishes once");
        s.tick(l1, "en_us", false);
        check(s.builds == 1, "steady tick does not rebuild");

        // 2. Tick observes new Language L2 while LoadingOverlay is active, then reloadFinished runs.
        s.tick(l2, "en_us", true);
        s.tick(l2, "en_us", true);
        check(s.builds == 1, "tick defers L2 during pending reload");
        s.reloadFinished(l2, "en_us");
        check(s.builds == 2, "reloadFinished publishes L2 once (same locale code)");
        s.tick(l2, "en_us", true);  // overlay fading out
        s.tick(l2, "en_us", false); // overlay cleared
        check(s.builds == 2, "post-reload ticks do not rebuild");

        // 3. Reverse order without overlay: tick publishes L3 right before reloadFinished fires.
        s.tick(l3, "en_us", false);
        check(s.builds == 3, "tick publishes L3 when no overlay active");
        s.reloadFinished(l3, "en_us");
        check(s.builds == 3, "reloadFinished coalesces already-published L3");

        // 4. Reload that keeps the exact same Language instance as the previous reload still rebuilds.
        s.reloadFinished(l3, "en_us");
        check(s.builds == 4, "same-instance reload after prior reload still rebuilds");

        // 5. True language switch without a pack reload (new code, and new instance).
        s.tick(l3, "de_de", false);
        check(s.builds == 5, "language code switch without reload publishes immediately");
        s.tick(l4, "de_de", false);
        check(s.builds == 6, "language instance switch without reload publishes immediately");

        // 6. Failed reload (overlay clears without reloadFinished) and failed publish retry.
        Object l5 = new Object();
        s.tick(l5, "de_de", true);
        check(s.builds == 6, "deferred during failing reload");
        s.failNextPublish = true;
        s.tick(l5, "de_de", false);
        check(s.builds == 7 && s.lastLang == l4, "failed publish leaves previous snapshot tracked");
        s.tick(l5, "de_de", false);
        check(s.builds == 8 && s.lastLang == l5, "next tick retries and succeeds");

        // 7. Failed publish inside reloadFinished keeps dirty=true and retries after overlay clears.
        Object l6 = new Object();
        s.failNextPublish = true;
        s.reloadFinished(l6, "fr_fr");
        check(s.builds == 9 && s.dirty, "failed reload publish keeps dirty");
        s.tick(l6, "fr_fr", true);
        check(s.builds == 9, "retry deferred while overlay still active");
        s.tick(l6, "fr_fr", false);
        check(s.builds == 10 && !s.dirty && s.lastLang == l6, "retry succeeds after overlay clears");

        // 8. Null current language (e.g. mc == null) always marks dirty on reload.
        check(Mc264HostAssets.shouldMarkLocaleDirtyOnReload(null, "en_us", false, l1, "en_us", null),
            "null curLang marks dirty");

        testSpriteBundleCacheReuseAndInvalidation();

        System.out.println("[Mc264HostAssetsTest] PASS (" + checks + " checks)");
    }

    private static net.minecraft.server.packs.resources.ResourceManager stubRm(
        java.util.List<net.minecraft.server.packs.PackResources> packs,
        net.minecraft.server.packs.PackResources resSource,
        java.util.Map<net.minecraft.resources.Identifier, byte[]> data,
        int[] opens
    ) {
        java.util.function.Function<net.minecraft.resources.Identifier, net.minecraft.server.packs.resources.Resource> mk =
            id -> new net.minecraft.server.packs.resources.Resource(resSource, () -> {
                opens[0]++;
                return new java.io.ByteArrayInputStream(data.get(id));
            });
        return (net.minecraft.server.packs.resources.ResourceManager) java.lang.reflect.Proxy.newProxyInstance(
            Mc264HostAssetsTest.class.getClassLoader(),
            new Class<?>[] { net.minecraft.server.packs.resources.ResourceManager.class },
            (_, m, a) -> switch (m.getName()) {
                case "listPacks" -> packs.stream();
                case "getResource" -> {
                    var id = (net.minecraft.resources.Identifier) a[0];
                    yield data.containsKey(id) ? java.util.Optional.of(mk.apply(id)) : java.util.Optional.empty();
                }
                case "listResources" -> {
                    if (!"textures/gui/sprites".equals(a[0])) yield java.util.Map.of();
                    java.util.Map<net.minecraft.resources.Identifier, net.minecraft.server.packs.resources.Resource> out =
                        new java.util.LinkedHashMap<>();
                    for (var id : data.keySet()) {
                        if (id.getPath().startsWith("textures/gui/sprites/")) out.put(id, mk.apply(id));
                    }
                    yield out;
                }
                default -> throw new AssertionError("unexpected " + m);
            }
        );
    }

    private static void testSpriteBundleCacheReuseAndInvalidation() {
        Mc264HostAssets.reset();
        try {
            // Budget helper scales down on small heaps and caps at 4 MiB.
            check(Mc264HostAssets.spriteCacheBudgetBytes(0L) == 0, "budget 0");
            check(Mc264HostAssets.spriteCacheBudgetBytes(64L * 1024 * 1024) == 2 * 1024 * 1024, "budget 64MiB -> 2MiB");
            check(Mc264HostAssets.spriteCacheBudgetBytes(2L * 1024 * 1024 * 1024) == Mc264HostAssets.SPRITE_CACHE_MAX_BYTES,
                "budget capped at 4MiB");

            var vp1 = new com.marrow.hostcore.VirtualPackV2(com.marrow.hostcore.HostAbi.MC_26_4_1);
            var vp2 = new com.marrow.hostcore.VirtualPackV2(com.marrow.hostcore.HostAbi.MC_26_4_1);
            var loc1 = new net.minecraft.server.packs.PackLocationInfo(
                "marrow:virtual", null, null, java.util.Optional.empty());
            var loc2 = new net.minecraft.server.packs.PackLocationInfo(
                "marrow:other", null, null, java.util.Optional.empty());
            var pack1 = new MarrowPackResources(loc1, vp1);
            var pack2 = new MarrowPackResources(loc2, vp2);

            byte[] pngA = new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0, 0, 16, 0, 0, 0, 16, 1
            };
            byte[] pngB = pngA.clone();
            pngB[pngB.length - 1] = 2;

            // Pure stamp + key checks run even on the 18-JAR compile-only classpath.
            var st1 = Mc264HostAssets.stampPackIfCacheable(pack1);
            var st1b = Mc264HostAssets.stampPackIfCacheable(pack1);
            var st2 = Mc264HostAssets.stampPackIfCacheable(pack2);
            check(st1 != null && st1.matches(st1b), "same vpack matches");
            check(st2 != null && !st1.matches(st2), "distinct vpack has distinct revision");
            long revBefore = vp1.assetRevision();
            vp1.invalidateIndex();
            check(vp1.assetRevision() != revBefore, "invalidateIndex bumps assetRevision");
            check(!st1.matches(Mc264HostAssets.stampPackIfCacheable(pack1)), "stale stamp rejected");
            byte[] hdr = new byte[24];
            Mc264HostAssets.writeMsprEpoch(hdr, 0x0A0B0C0D);
            check(java.nio.ByteBuffer.wrap(hdr).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(20) == 0x0A0B0C0D,
                "writeMsprEpoch LE");
            if (Mc264HostAssetsTest.class.getClassLoader().getResource("io/netty/handler/codec/DecoderException.class") == null) {
                System.out.println("[Mc264HostAssetsTest] SKIP Identifier-based sprite bundle reuse checks on compile-only CP");
                return;
            }

            var iconId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/gui/sprites/icon.png");
            var orbId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/entity/orb.png");
            java.util.Map<net.minecraft.resources.Identifier, byte[]> data = new java.util.LinkedHashMap<>();
            data.put(iconId, pngA);
            data.put(orbId, pngA);
            java.util.List<net.minecraft.server.packs.PackResources> packs = new java.util.ArrayList<>();
            packs.add(pack1);
            int[] opens = new int[1];
            var rm = stubRm(packs, pack1, data, opens);

            // 1. Cold build reads resources and populates cache.
            byte[] b1 = Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 1, null).clone();
            check(opens[0] == 1, "cold build opens icon once");
            check(Mc264HostAssets.cachedSpriteBundleBytes() == b1.length, "cached bytes tracked");

            // 2. Unchanged reloads advance epoch at offset 20 with zero resource opens.
            byte[] b2 = Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 2, null).clone();
            byte[] b3 = Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 0x01020304, null).clone();
            check(opens[0] == 1, "unchanged reloads open 0 resources");
            check(b2.length == b1.length && b3.length == b1.length, "reused length matches");
            var bb3 = java.nio.ByteBuffer.wrap(b3).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            check(bb3.getInt(20) == 0x01020304, "epoch patched LE at offset 20");
            check(com.marrow.hostcore.HostAssetsCodec.hasValidMsprHeader(b3, com.marrow.hostcore.HostAssetsCodec.MSPR_MAX_BYTES),
                "patched MSPR header valid");
            byte[] b1Check = b1.clone();
            Mc264HostAssets.writeMsprEpoch(b1Check, 0x01020304);
            check(java.util.Arrays.equals(b1Check, b3), "only epoch bytes changed");

            // 3. VirtualPackV2 mutation (changed PNG under same ID via dev override) invalidates cache.
            data.put(iconId, pngB);
            vp1.putDevAssetOverride("assets/demo/textures/gui/sprites/icon.png", pngB);
            byte[] b4 = Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 4, null).clone();
            check(opens[0] == 2, "vpack mutation triggers rebuild");
            check(b4[b4.length - 1] == 2, "rebuilt bundle contains updated PNG");

            // 4. Required sprite added -> rebuilds, and subsequent hit replays publishedRequired.
            check(Mc264HostAssets.requireSprite(rm, orbId.toString(), 0, false) != null, "require orb");
            int opensBeforeReq = opens[0];
            var pub5 = new java.util.HashSet<String>();
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 5, pub5);
            check(opens[0] > opensBeforeReq && pub5.contains(orbId.toString()), "new required sprite rebuilds");
            int opensAfterReq = opens[0];
            var pub6 = new java.util.HashSet<String>();
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 6, pub6);
            check(opens[0] == opensAfterReq && pub6.contains(orbId.toString()), "cache hit replays publishedRequired");

            // 5. Pack order change invalidates cache.
            packs.add(pack2);
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 7, null);
            int opensAfterAdd = opens[0];
            check(opensAfterAdd > opensAfterReq, "adding pack rebuilds");
            packs.set(0, pack2);
            packs.set(1, pack1);
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 8, null);
            int opensAfterSwap = opens[0];
            check(opensAfterSwap > opensAfterAdd, "reordering packs rebuilds");

            // 6. Mutable/unknown pack (e.g. user folder/zip/custom pack) bypasses and clears cache.
            var mutablePack = (net.minecraft.server.packs.PackResources) java.lang.reflect.Proxy.newProxyInstance(
                Mc264HostAssetsTest.class.getClassLoader(),
                new Class<?>[] { net.minecraft.server.packs.PackResources.class },
                (_, m, _) -> "packId".equals(m.getName()) ? "file/user_pack" : null
            );
            packs.add(mutablePack);
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 9, null);
            check(Mc264HostAssets.cachedSpriteBundleBytes() == 0, "mutable pack clears cache");
            int opensMut1 = opens[0];
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 10, null);
            check(opens[0] > opensMut1, "mutable pack always rebuilds");

            // 7. Tight cache budget skips retaining the bundle.
            packs.remove(packs.size() - 1);
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 11, null, 16);
            check(Mc264HostAssets.cachedSpriteBundleBytes() == 0, "over-budget bundle not cached");

            // 8. reset() clears retained cache.
            Mc264HostAssets.buildOrReuseClientSpritesBundle(null, rm, null, 12, null);
            check(Mc264HostAssets.cachedSpriteBundleBytes() > 0, "re-cached");
            Mc264HostAssets.reset();
            check(Mc264HostAssets.cachedSpriteBundleBytes() == 0, "reset clears cache");
        } finally {
            Mc264HostAssets.reset();
        }
    }
}