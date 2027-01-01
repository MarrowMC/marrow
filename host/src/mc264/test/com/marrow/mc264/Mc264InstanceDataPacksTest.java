package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.VirtualPackV2;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.FolderRepositorySource;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.validation.DirectoryValidator;

/**
 * Unit tests for instance-level {@code <gameDir>/datapacks/*.zip} discovery and
 * {@link PackRepository} registration on Minecraft {@code 26.4.1}.
 */
public final class Mc264InstanceDataPacksTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static final String VALID_MCMETA =
        "{\"pack\":{\"min_format\":129,\"max_format\":129,\"description\":\"Sample data pack\"}}";
    private static int checks;

    private Mc264InstanceDataPacksTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        check(HostAbi.ABI_SCHEMA_HASH == 0x115DB6A9205AF6A3L, "ABI_SCHEMA_HASH preserved");
        testDiscoveryPure();
        testDiscoveryCap();
        testDiscoverySymlinks();

        ClassLoader cl = Mc264InstanceDataPacksTest.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                hasRuntime = false;
                break;
            }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testServerRepositoryAndWorldConfig();
            System.out.println("[Mc264InstanceDataPacksTest] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264InstanceDataPacksTest] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static void testDiscoveryPure() throws Exception {
        check(MarrowPackResources.discoverInstanceDataPackZips(null).isEmpty(), "null gameDir is a no-op");

        Path tmp = Files.createTempDirectory("marrow-idp-pure-");
        try {
            // Missing datapacks directory.
            check(MarrowPackResources.discoverInstanceDataPackZips(tmp).isEmpty(), "missing dir is a no-op");

            // Regular file named "datapacks".
            Path dp = tmp.resolve(MarrowPackResources.INSTANCE_DATAPACKS_DIR);
            Files.writeString(dp, "not a dir", StandardCharsets.UTF_8);
            check(MarrowPackResources.discoverInstanceDataPackZips(tmp).isEmpty(), "file named datapacks is skipped");
            Files.delete(dp);

            // Empty directory.
            Files.createDirectory(dp);
            check(MarrowPackResources.discoverInstanceDataPackZips(tmp).isEmpty(), "empty dir is a no-op");

            // Valid names (case-insensitive .zip) plus ignored entries.
            Files.writeString(dp.resolve("beta.zip"), "x", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve("Alpha.ZIP"), "x", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve("Gamma.Zip"), "x", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve(".marrow-datapacks.json"), "{}", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve(".hidden.zip"), "x", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve(".zip"), "x", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve("readme.txt"), "x", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve("mod.jar"), "x", StandardCharsets.UTF_8);
            Files.createDirectory(dp.resolve("folder.zip"));
            Path sub = Files.createDirectory(dp.resolve("sub"));
            Files.writeString(sub.resolve("nested.zip"), "x", StandardCharsets.UTF_8);

            List<String> names = MarrowPackResources.discoverInstanceDataPackZips(tmp).stream()
                .map(p -> p.getFileName().toString())
                .toList();
            check(names.equals(List.of("Alpha.ZIP", "Gamma.Zip", "beta.zip")),
                "deterministic sorted direct .zip children only: " + names);

            // CLIENT_RESOURCES returns immediately without emitting any pack.
            List<Pack> client = new ArrayList<>();
            MarrowPackResources.loadInstanceDataPacks(tmp, PackType.CLIENT_RESOURCES, client::add);
            check(client.isEmpty(), "CLIENT_RESOURCES ignored");
        } finally {
            deleteTree(tmp);
        }
    }

    private static void testDiscoveryCap() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-idp-cap-");
        try {
            Path dp = Files.createDirectory(tmp.resolve(MarrowPackResources.INSTANCE_DATAPACKS_DIR));
            int total = MarrowPackResources.MAX_INSTANCE_DATAPACKS + 4;
            for (int i = 0; i < total; i++) {
                Files.write(dp.resolve(String.format("p%03d.zip", i)), new byte[0]);
            }
            List<Path> found = MarrowPackResources.discoverInstanceDataPackZips(tmp);
            check(found.size() == MarrowPackResources.MAX_INSTANCE_DATAPACKS,
                "capped at MAX_INSTANCE_DATAPACKS: " + found.size());
            check(found.get(0).getFileName().toString().equals("p000.zip"), "cap keeps first sorted entry");
            check(found.get(found.size() - 1).getFileName().toString()
                .equals(String.format("p%03d.zip", MarrowPackResources.MAX_INSTANCE_DATAPACKS - 1)),
                "cap keeps deterministic last entry");
        } finally {
            deleteTree(tmp);
        }
    }

    private static void testDiscoverySymlinks() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-idp-sym-");
        try {
            Path away = Files.createDirectory(tmp.resolve("away"));
            Path targetZip = away.resolve("outside.zip");
            Files.writeString(targetZip, "x", StandardCharsets.UTF_8);

            Path gameLinkedDir = Files.createDirectory(tmp.resolve("g1"));
            try {
                Files.createSymbolicLink(gameLinkedDir.resolve(MarrowPackResources.INSTANCE_DATAPACKS_DIR), away);
            } catch (UnsupportedOperationException | IOException | SecurityException ex) {
                // Symlink creation requires elevated privileges on some Windows setups.
                return;
            }
            check(MarrowPackResources.discoverInstanceDataPackZips(gameLinkedDir).isEmpty(),
                "symlinked datapacks dir is skipped");

            Path gameLinkedFile = Files.createDirectory(tmp.resolve("g2"));
            Path dp = Files.createDirectory(gameLinkedFile.resolve(MarrowPackResources.INSTANCE_DATAPACKS_DIR));
            Files.writeString(dp.resolve("real.zip"), "x", StandardCharsets.UTF_8);
            Files.createSymbolicLink(dp.resolve("linked.zip"), targetZip);
            List<String> names = MarrowPackResources.discoverInstanceDataPackZips(gameLinkedFile).stream()
                .map(p -> p.getFileName().toString())
                .toList();
            check(names.equals(List.of("real.zip")), "symlinked .zip file is skipped: " + names);
        } finally {
            deleteTree(tmp);
        }
    }

    private static void testServerRepositoryAndWorldConfig() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-idp-repo-");
        try {
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            Path gameDir = Files.createDirectory(tmp.resolve("instance"));

            // 1. Bare-Marrow parity when <gameDir>/datapacks is absent or empty.
            List<String> absentIds = new ArrayList<>();
            MarrowPackResources.repositorySource(vp, PackType.SERVER_DATA, () -> gameDir)
                .loadPacks(p -> absentIds.add(p.getId()));
            check(absentIds.equals(List.of(MarrowPackResources.PACK_ID)),
                "absent datapacks dir adds zero packs: " + absentIds);

            Path dp = Files.createDirectory(gameDir.resolve(MarrowPackResources.INSTANCE_DATAPACKS_DIR));
            List<String> emptyIds = new ArrayList<>();
            MarrowPackResources.repositorySource(vp, PackType.SERVER_DATA, () -> gameDir)
                .loadPacks(p -> emptyIds.add(p.getId()));
            check(emptyIds.equals(List.of(MarrowPackResources.PACK_ID)),
                "empty datapacks dir adds zero packs: " + emptyIds);

            // 2. Populate valid, invalid, missing-mcmeta, and hidden files.
            String recipeJson = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:dirt\"],\"result\":{\"id\":\"minecraft:stick\"}}";
            writeZip(dp.resolve("alpha.zip"),
                "pack.mcmeta", VALID_MCMETA,
                "data/sample/recipe/stick.json", recipeJson);
            writeZip(dp.resolve("beta.ZIP"),
                "pack.mcmeta", VALID_MCMETA,
                "data/sample/tags/block/empty.json", "{\"values\":[]}");
            writeZip(dp.resolve("nometa.zip"),
                "data/sample/recipe/ignored.json", "{}");
            Files.writeString(dp.resolve("broken.zip"), "not a valid zip archive", StandardCharsets.UTF_8);
            Files.writeString(dp.resolve(".marrow-datapacks.json"), "{\"files\":[\"alpha.zip\"]}", StandardCharsets.UTF_8);

            // 3. CLIENT_RESOURCES ignores instance data packs.
            List<String> clientIds = new ArrayList<>();
            MarrowPackResources.repositorySource(vp, PackType.CLIENT_RESOURCES, () -> gameDir)
                .loadPacks(p -> clientIds.add(p.getId()));
            check(clientIds.equals(List.of(MarrowPackResources.PACK_ID)),
                "CLIENT_RESOURCES ignores instance data packs: " + clientIds);

            // 4. SERVER_DATA emits valid packs in deterministic order and skips invalid ZIPs.
            String alphaId = MarrowPackResources.INSTANCE_DATAPACK_ID_PREFIX + "alpha.zip";
            String betaId = MarrowPackResources.INSTANCE_DATAPACK_ID_PREFIX + "beta.ZIP";
            List<Pack> emitted = new ArrayList<>();
            MarrowPackResources.repositorySource(vp, PackType.SERVER_DATA, () -> gameDir)
                .loadPacks(emitted::add);
            List<String> serverIds = emitted.stream().map(Pack::getId).toList();
            check(serverIds.equals(List.of(MarrowPackResources.PACK_ID, alphaId, betaId)),
                "SERVER_DATA emits valid sorted instance packs only: " + serverIds);

            for (Pack p : emitted.subList(1, emitted.size())) {
                check(p.getPackSource().shouldAddAutomatically(), "auto-add enabled for " + p.getId());
                check(!p.isRequired(), "player-toggleable (not required) for " + p.getId());
                check(!p.isFixedPosition(), "not fixed position for " + p.getId());
                check(p.getDefaultPosition() == Pack.Position.TOP, "default position TOP for " + p.getId());
                check(p.location().knownPackInfo().isEmpty(), "no Marrow KnownPack promotion for " + p.getId());
            }

            // 5. No collision with a world's own file/alpha.zip, and auto-enabled in CreateWorldScreen initMode.
            Path worldDp = Files.createDirectories(tmp.resolve("world/datapacks"));
            writeZip(worldDp.resolve("alpha.zip"),
                "pack.mcmeta", VALID_MCMETA,
                "data/worldonly/tags/block/empty.json", "{\"values\":[]}");
            DirectoryValidator validator = new DirectoryValidator(p -> true);
            RepositorySource[] raw = new RepositorySource[] {
                new ServerPacksSource(validator),
                new FolderRepositorySource(worldDp, PackType.SERVER_DATA, PackSource.WORLD, validator)
            };
            RepositorySource[] wrapped = (RepositorySource[]) MarrowPackResources.wrapSources(raw, vp, gameDir);
            PackRepository repo = new PackRepository(wrapped);

            WorldDataConfiguration created = MinecraftServer.configurePackRepository(
                repo, WorldDataConfiguration.DEFAULT, true, false
            );
            check(repo.isAvailable(alphaId) && repo.isAvailable("file/alpha.zip"),
                "instance and world alpha.zip coexist without ID collision: " + repo.getAvailableIds());
            check(repo.getSelectedIds().contains(alphaId) && repo.getSelectedIds().contains(betaId),
                "new world auto-enables instance data packs: " + repo.getSelectedIds());
            check(created.dataPacks().getEnabled().contains(alphaId),
                "resulting WorldDataConfiguration records instance pack enabled");

            try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, repo.openAllSelected())) {
                Optional<Resource> res = rm.getResource(Identifier.fromNamespaceAndPath("sample", "recipe/stick.json"));
                check(res.isPresent(), "resource from instance data pack zip is readable");
                try (InputStream in = res.orElseThrow().open()) {
                    String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    check(text.equals(recipeJson), "resource content matches synthetic zip");
                }
            }

            // 6. Existing world that explicitly disabled alpha.zip keeps it disabled.
            WorldDataConfiguration existing = new WorldDataConfiguration(
                new DataPackConfig(List.of("vanilla"), List.of(alphaId)),
                FeatureFlags.DEFAULT_FLAGS
            );
            WorldDataConfiguration reloaded = MinecraftServer.configurePackRepository(repo, existing, false, false);
            check(!repo.getSelectedIds().contains(alphaId),
                "existing world DataPacks.Disabled is respected: " + repo.getSelectedIds());
            check(reloaded.dataPacks().getDisabled().contains(alphaId),
                "disabled instance pack stays in DataPacks.Disabled");
            check(repo.getSelectedIds().contains(betaId),
                "non-disabled instance pack remains selectable/enabled: " + repo.getSelectedIds());
        } finally {
            deleteTree(tmp);
        }
    }

    private static void writeZip(Path dst, String... entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(dst))) {
            for (int i = 0; i < entries.length; i += 2) {
                zos.putNextEntry(new ZipEntry(entries[i]));
                zos.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
