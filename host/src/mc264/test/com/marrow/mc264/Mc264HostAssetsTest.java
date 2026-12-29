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

        System.out.println("[Mc264HostAssetsTest] PASS (" + checks + " checks)");
    }
}