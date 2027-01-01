package com.marrow.mc264;

import com.mojang.datafixers.DataFixer;
import com.mojang.serialization.Dynamic;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;

/** Current data never builds the fixers, and older data gets the game's own result. */
public final class LazyDataFixersTest {
    /** Loads the game and the host again, so the test sees which classes were needed. */
    private static final class Recording extends URLClassLoader {
        final Set<String> loaded = ConcurrentHashMap.newKeySet();

        Recording(URL[] urls) {
            super(urls, ClassLoader.getPlatformClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            loaded.add(name);
            return super.findClass(name);
        }
    }

    private LazyDataFixersTest() {}

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Dynamic<Tag> level(int version) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("DataVersion", version);
        tag.putString("LevelName", "world");
        return new Dynamic<>(NbtOps.INSTANCE, tag);
    }

    /** Called in the recording loader. */
    public static void currentData() throws Exception {
        SharedConstants.tryDetectVersion();
        int current = SharedConstants.getCurrentVersion().dataVersion().version();
        DataFixer fixer = LazyDataFixers.getDataFixer();
        var data = new Dynamic<Tag>(NbtOps.INSTANCE, new CompoundTag());
        check(fixer.update(References.ITEM_STACK, data, current, current) == data, "current data is returned as is");
        check(!LazyDataFixers.getFileFixer().requiresFileFixing(current), "current worlds need no file fixing");
        check(NbtUtils.getDataVersion(LazyDataFixers.getFileFixer().fix(null, level(current), null)) == current,
            "opening a current world");
        LazyDataFixers.optimize(Set.of(References.LEVEL)).join();
    }

    /** Called in the recording loader. */
    public static void olderData() throws Exception {
        int current = SharedConstants.getCurrentVersion().dataVersion().version();
        CompoundTag grass = new CompoundTag();
        grass.putString("id", "minecraft:grass");
        grass.putByte("Count", (byte) 3);
        var old = new Dynamic<Tag>(NbtOps.INSTANCE, grass);
        Tag lazy = LazyDataFixers.getDataFixer().update(References.ITEM_STACK, old, 3000, current).getValue();
        check(lazy.equals(DataFixers.getDataFixer().update(References.ITEM_STACK, old, 3000, current).getValue()),
            "same result as the game");
        check(lazy.toString().contains("minecraft:short_grass"), "upgraded " + lazy);
        check(LazyDataFixers.getFileFixer().fix(null, level(current), null).getValue()
            .equals(DataFixers.getFileFixer().fix(null, level(current), null).getValue()), "same level data as the game");
        for (int version : new int[] {100, 3000, current - 1, current, current + 1}) {
            check(LazyDataFixers.getFileFixer().requiresFileFixing(version)
                == DataFixers.getFileFixer().requiresFileFixing(version), "file fixing from " + version);
        }
    }

    public static void main(String[] args) throws Exception {
        ClassLoader cl = LazyDataFixersTest.class.getClassLoader();
        if (cl.getResource("org/slf4j/LoggerFactory.class") == null
            || cl.getResource("com/mojang/logging/LogUtils.class") == null) {
            System.out.println(
                "[LazyDataFixersTest] SKIPPED: compile-only MARROW_MC264_CP "
                    + "(set MARROW_MC264_RUNTIME_CP for runtime logging)"
            );
            return;
        }
        String[] path = System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator));
        URL[] urls = new URL[path.length];
        for (int i = 0; i < path.length; i++) urls[i] = Path.of(path[i]).toUri().toURL();
        try (Recording loader = new Recording(urls)) {
            Class<?> inside = loader.loadClass(LazyDataFixersTest.class.getName());
            String oldest = "net.minecraft.util.datafix.schemas.V99";
            inside.getMethod("currentData").invoke(null);
            check(!loader.loaded.contains(oldest), "current data built the fixers");
            inside.getMethod("olderData").invoke(null);
            check(loader.loaded.contains(oldest), "older data built the fixers");
        }
        System.out.println("[LazyDataFixersTest] PASS");
    }
}
