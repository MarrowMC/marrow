package com.marrow.mc264;

import com.mojang.datafixers.DSL.TypeReference;
import com.mojang.datafixers.DataFixer;
import com.mojang.datafixers.DataFixerBuilder;
import com.mojang.datafixers.schemas.Schema;
import com.mojang.serialization.Dynamic;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.filefix.FileFixException;
import net.minecraft.util.filefix.FileFixerUpper;
import net.minecraft.util.worldupdate.UpgradeProgress;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * Stands in for {@link DataFixers}, whose class initializer builds every fixer since 2014 and keeps
 * them for good. Data already on the current version never reaches it, so the first older data does
 * the building.
 */
public final class LazyDataFixers {
    private static final int CURRENT = SharedConstants.getCurrentVersion().dataVersion().version();

    private static final DataFixer DATA = new DataFixer() {
        @Override
        public <T> Dynamic<T> update(TypeReference type, Dynamic<T> input, int version, int newVersion) {
            return version >= newVersion ? input : DataFixers.getDataFixer().update(type, input, version, newVersion);
        }

        @Override
        public Schema getSchema(int key) {
            return DataFixers.getDataFixer().getSchema(key);
        }
    };

    private static final DataFixerBuilder.Result RESULT = new DataFixerBuilder(0).new Result(null) {
        @Override
        public DataFixer fixer() {
            return DATA;
        }
    };

    private static final FileFixerUpper FILES = new FileFixerUpper(RESULT, List.of(), 0) {
        @Override
        public boolean requiresFileFixing(int levelDataVersion) {
            return levelDataVersion < CURRENT && DataFixers.getFileFixer().requiresFileFixing(levelDataVersion);
        }

        /** The game calls this for every world it opens, and only stamps the version on a current one. */
        @Override
        public Dynamic<?> fix(
            LevelStorageSource.LevelStorageAccess world, Dynamic<?> levelData, UpgradeProgress progress, int toVersion
        ) throws FileFixException {
            return requiresFileFixing(NbtUtils.getDataVersion(levelData))
                ? DataFixers.getFileFixer().fix(world, levelData, progress, toVersion)
                : super.fix(world, levelData, progress, toVersion);
        }
    };

    private LazyDataFixers() {}

    public static DataFixer getDataFixer() {
        return DATA;
    }

    public static FileFixerUpper getFileFixer() {
        return FILES;
    }

    /** The game optimizes the world list's fixers at every start. Here the first older world does it. */
    public static CompletableFuture<?> optimize(Set<TypeReference> types) {
        return CompletableFuture.completedFuture(null);
    }
}
