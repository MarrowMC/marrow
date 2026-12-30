package com.marrow.mc264;

import com.marrow.hostcore.CommandSuggestions;
import com.marrow.hostcore.CommandTreeCodec;
import com.marrow.hostcore.CommandTreeCodec.CommandDef;
import com.marrow.hostcore.CommandTreeCodec.NodeDef;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.DoubleArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.FloatArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.LongArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.Permissions;

/**
 * Registers declarative {@code MCMD} v1 mod command trees into Minecraft {@code 26.4.1}'s
 * server {@link Commands} dispatcher and client {@link SuggestionBox} dispatcher.
 *
 * <p>Contains zero {@code net.minecraft.client.*} references so it verifies and runs cleanly on
 * both dedicated servers and clients. Uses {@code 26.4.1}'s {@code SerializableArgument} wrappers,
 * {@link Commands#hasPermission} ({@link PermissionProviderCheck}), and
 * {@link SuggestionProviders#serverOnly} so {@code SuggestionBox.fromFullTree} and
 * {@code ClientboundCommandsPacket} serialize every node without throwing.
 */
public final class Mc264Brigadier {
    private static final ThreadLocal<Boolean> IN_BRIGADIER_EXEC = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<java.util.ArrayDeque<CommandContext<CommandSourceStack>>> ACTIVE_SERVER_CTX = new ThreadLocal<>();
    private static final ThreadLocal<java.util.ArrayDeque<CommandSourceStack>> ACTIVE_EXEC_SOURCE = new ThreadLocal<>();
    private static final Command<SuggestionContext> CLIENT_NOOP = ctx -> 0;
    private static volatile java.util.Set<String> registeredServerRoots = java.util.Set.of();

    private Mc264Brigadier() {}

    /** Tail hook on {@code Commands.registerVanillaCommands(CommandDispatcher, CommandSelection, CommandBuildContext)}. */
    public static void onRegisterServerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        if (dispatcher == null) return;
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null) return;
        List<CommandDef> defs = rt.commandDefs();
        registerServerCommands(dispatcher, defs, rt);
    }

    /** Registers all {@code SIDE_SERVER} definitions onto {@code dispatcher}, skipping conflicts. */
    public static int registerServerCommands(
        CommandDispatcher<CommandSourceStack> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt
    ) {
        return registerServerCommands(dispatcher, defs, rt, rt != null ? rt.commandSuggestions() : null);
    }

    static int registerServerCommands(
        CommandDispatcher<CommandSourceStack> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt,
        CommandSuggestions store
    ) {
        if (dispatcher == null || defs == null || defs.isEmpty()) {
            registeredServerRoots = java.util.Set.of();
            if (store != null) {
                store.setRegisteredRoots(CommandTreeCodec.SIDE_SERVER, Map.of());
            }
            return 0;
        }
        java.util.Set<String> roots = new java.util.LinkedHashSet<>();
        Map<String, String> rootOwners = new LinkedHashMap<>();
        int count = 0;
        for (CommandDef def : defs) {
            if (def.side() != CommandTreeCodec.SIDE_SERVER || def.nodes().isEmpty()) continue;
            String canonicalRoot = def.rootName();
            String ownerMod = def.ownerMod();
            List<String> names = new ArrayList<>(1 + def.aliases().size());
            names.add(canonicalRoot);
            names.addAll(def.aliases());
            List<List<Integer>> children = buildChildren(def.nodes());
            boolean registeredAny = false;
            for (String rootName : names) {
                if (!CommandTreeCodec.isValidToken(rootName) || CommandTreeCodec.isReservedRoot(rootName)) continue;
                if (dispatcher.getRoot().getChild(rootName) != null) {
                    if (rt != null) {
                        rt.diagnostics().warn("CMD_ROOT_CONFLICT",
                            "Skipped server command /" + rootName + " from " + ownerMod + ": root already registered");
                    }
                    continue;
                }
                LiteralArgumentBuilder<CommandSourceStack> root = buildServerLiteral(
                    def.nodes(), children, 0, rootName, ownerMod, canonicalRoot, canonicalRoot, 0, rt, store);
                dispatcher.register(root);
                roots.add(rootName);
                registeredAny = true;
                count++;
            }
            if (CommandTreeCodec.isValidToken(canonicalRoot)) {
                rootOwners.putIfAbsent(canonicalRoot, registeredAny ? ownerMod : "");
            }
        }
        registeredServerRoots = java.util.Set.copyOf(roots);
        if (store != null) {
            store.setRegisteredRoots(CommandTreeCodec.SIDE_SERVER, rootOwners);
        }
        return count;
    }

    /** Registers all {@code SIDE_CLIENT} definitions onto the client {@link SuggestionBox} dispatcher. */
    public static int registerClientCommands(
        CommandDispatcher<SuggestionContext> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt
    ) {
        return registerClientCommands(dispatcher, defs, rt, rt != null ? rt.commandSuggestions() : null);
    }

    static int registerClientCommands(
        CommandDispatcher<SuggestionContext> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt,
        CommandSuggestions store
    ) {
        if (dispatcher == null || defs == null || defs.isEmpty()) {
            if (store != null) {
                store.setRegisteredRoots(CommandTreeCodec.SIDE_CLIENT, Map.of());
            }
            return 0;
        }
        PermissionProviderCheck<SuggestionContext> restricted =
            Commands.hasPermission(SuggestionBox.RESTRICTED_COMMAND_CHECK);
        Map<String, String> rootOwners = new LinkedHashMap<>();
        int count = 0;
        for (CommandDef def : defs) {
            if (def.side() != CommandTreeCodec.SIDE_CLIENT || def.nodes().isEmpty()) continue;
            String canonicalRoot = def.rootName();
            String ownerMod = def.ownerMod();
            List<String> names = new ArrayList<>(1 + def.aliases().size());
            names.add(canonicalRoot);
            names.addAll(def.aliases());
            List<List<Integer>> children = buildChildren(def.nodes());
            boolean registeredAny = false;
            for (String rootName : names) {
                if (!CommandTreeCodec.isValidToken(rootName) || CommandTreeCodec.isReservedRoot(rootName)) continue;
                if (dispatcher.getRoot().getChild(rootName) != null) {
                    if (rt != null) {
                        rt.diagnostics().warn("CMD_ROOT_CONFLICT",
                            "Skipped client command /" + rootName + " from " + ownerMod + ": root already registered");
                    }
                    continue;
                }
                LiteralArgumentBuilder<SuggestionContext> root = buildClientLiteral(
                    def.nodes(), children, 0, rootName, ownerMod, canonicalRoot, canonicalRoot, store, restricted);
                dispatcher.register(root);
                registeredAny = true;
                count++;
            }
            if (CommandTreeCodec.isValidToken(canonicalRoot)) {
                rootOwners.putIfAbsent(canonicalRoot, registeredAny ? ownerMod : "");
            }
        }
        if (store != null) {
            store.setRegisteredRoots(CommandTreeCodec.SIDE_CLIENT, rootOwners);
        }
        return count;
    }

    /** Returns {@code true} while executing a registered server command via Brigadier's {@code .executes}. */
    static boolean isInBrigadierExec() {
        return Boolean.TRUE.equals(IN_BRIGADIER_EXEC.get());
    }

    static void pushServerContext(CommandContext<CommandSourceStack> ctx) {
        if (ctx == null) {
            return;
        }
        java.util.ArrayDeque<CommandContext<CommandSourceStack>> q = ACTIVE_SERVER_CTX.get();
        if (q == null) {
            q = new java.util.ArrayDeque<>(2);
            ACTIVE_SERVER_CTX.set(q);
        }
        q.addLast(ctx);
    }

    static void popServerContext() {
        java.util.ArrayDeque<CommandContext<CommandSourceStack>> q = ACTIVE_SERVER_CTX.get();
        if (q == null) {
            return;
        }
        q.pollLast();
        if (q.isEmpty()) {
            ACTIVE_SERVER_CTX.remove();
        }
    }

    static CommandContext<CommandSourceStack> currentServerContext() {
        java.util.ArrayDeque<CommandContext<CommandSourceStack>> q = ACTIVE_SERVER_CTX.get();
        return q != null ? q.peekLast() : null;
    }

    /** Clears any active server {@link CommandContext} stack on the calling thread (reset/uninstall). */
    static boolean pushExecSource(CommandSourceStack source) {
        if (source == null) {
            return false;
        }
        java.util.ArrayDeque<CommandSourceStack> q = ACTIVE_EXEC_SOURCE.get();
        if (q == null) {
            q = new java.util.ArrayDeque<>(2);
            ACTIVE_EXEC_SOURCE.set(q);
        }
        q.addLast(source);
        return true;
    }

    static void popExecSource() {
        java.util.ArrayDeque<CommandSourceStack> q = ACTIVE_EXEC_SOURCE.get();
        if (q == null) {
            return;
        }
        q.pollLast();
        if (q.isEmpty()) {
            ACTIVE_EXEC_SOURCE.remove();
        }
    }

    static CommandSourceStack currentExecSource() {
        java.util.ArrayDeque<CommandSourceStack> q = ACTIVE_EXEC_SOURCE.get();
        return q != null ? q.peekLast() : null;
    }

    static void clearActiveServerContexts() {
        ACTIVE_SERVER_CTX.remove();
        ACTIVE_EXEC_SOURCE.remove();
    }

    /**
     * Server-only, mutating handler for {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_COMMAND_SEND_SUCCESS}.
     * Delegates to the active {@code CommandExec} {@link CommandSourceStack#sendSuccess} with zero fallback to public chat.
     */
    static int hcCommandSendSuccess(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = com.marrow.hostcore.ServerPolicyCodec.COMMAND_SEND_SUCCESS_REQ_HDR_BYTES;
        if (in == null || inLen < hdr + 1 || in.length < inLen
            || inLen > hdr + com.marrow.hostcore.ServerPolicyCodec.COMMAND_SEND_SUCCESS_MAX_BYTES) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        int flags = in[0] & 0xFF;
        if ((flags & ~com.marrow.hostcore.ServerPolicyCodec.COMMAND_SEND_SUCCESS_FLAG_BROADCAST) != 0) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        net.minecraft.server.MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        CommandSourceStack src = currentExecSource();
        if (src == null) {
            return 1;
        }
        boolean broadcast = (flags & com.marrow.hostcore.ServerPolicyCodec.COMMAND_SEND_SUCCESS_FLAG_BROADCAST) != 0;
        if (broadcast && Mc264Adapter.permissionLevel(src) < 2) {
            return 1;
        }
        String text = com.marrow.hostcore.HudBridgeCodec.decodeStrictUtf8(in, hdr, inLen - hdr);
        if (text == null) {
            return 1;
        }
        com.mojang.serialization.DynamicOps<com.google.gson.JsonElement> ops =
            srv.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
        com.marrow.hostcore.HostDiagRing diag = ad.runtime() != null ? ad.runtime().diagnostics() : null;
        net.minecraft.network.chat.Component comp = Mc264PlayerOps.parseChatMessageJsonComponent(ops, text, diag);
        if (comp == null) {
            return 1;
        }
        src.sendSuccess(() -> comp, broadcast);
        out[0] = 1;
        return 1;
    }

    private static int writeCmdArgHeader(byte[] out, long total, int copied) {
        com.marrow.hostcore.HostCallCodec.putLe64(out, 0, total);
        com.marrow.hostcore.HostCallCodec.putLe32(out, 8, copied);
        return com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_RESP_HDR_BYTES;
    }

    /**
     * Server-only, read-only handler for {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_COMMAND_ARG_ENTITIES}.
     * Lazily resolves an {@link net.minecraft.commands.arguments.selector.EntitySelector} argument
     * on the active {@link #executeServer} {@link CommandContext} with its {@link CommandSourceStack}.
     */
    static int hcCommandArgEntities(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_REQ_HDR_BYTES || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_RESP_HDR_BYTES
            || out.length < com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_RESP_HDR_BYTES) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int nameLen = (in[0] & 0xFF) | ((in[1] & 0xFF) << 8);
        int pad = (in[2] & 0xFF) | ((in[3] & 0xFF) << 8);
        if (pad != 0 || inLen != com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_REQ_HDR_BYTES + nameLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (nameLen == 0 || nameLen > com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_NAME_MAX_BYTES
            || ad == null || ad.isServerStoppingOrStopped()) {
            return writeCmdArgHeader(out, -1L, 0);
        }
        net.minecraft.server.MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return writeCmdArgHeader(out, -1L, 0);
        }
        String name = com.marrow.hostcore.HudBridgeCodec.decodeStrictUtf8(
            in, com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_REQ_HDR_BYTES, nameLen);
        if (!com.marrow.hostcore.ServerPolicyCodec.isValidCommandArgName(name)) {
            return writeCmdArgHeader(out, -1L, 0);
        }
        return resolveCommandArgEntities(currentServerContext(), name, out, Math.min(outCap, out.length));
    }

    /** Resolves {@code name} as an {@code EntitySelector} on {@code ctx} and writes the 12+8*copied B reply. */
    static int resolveCommandArgEntities(
        CommandContext<CommandSourceStack> ctx, String name, byte[] out, int outCap
    ) {
        if (ctx == null || !com.marrow.hostcore.ServerPolicyCodec.isValidCommandArgName(name)) {
            return writeCmdArgHeader(out, -1L, 0);
        }
        final net.minecraft.commands.arguments.selector.EntitySelector selector;
        try {
            selector = ctx.getArgument(name, net.minecraft.commands.arguments.selector.EntitySelector.class);
        } catch (IllegalArgumentException | NullPointerException ex) {
            return writeCmdArgHeader(out, -1L, 0);
        }
        if (selector == null) {
            return writeCmdArgHeader(out, -1L, 0);
        }
        CommandSourceStack source = ctx.getSource();
        if (source == null) {
            return writeCmdArgHeader(out, -1L, 0);
        }
        final List<? extends net.minecraft.world.entity.Entity> found;
        try {
            // In 26.4.1, findEntities calls checkPermissions(source) and delegates to findPlayers
            // when !includesEntities, returning an empty list when nothing matches.
            found = selector.findEntities(source);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException ex) {
            var type = ex.getType();
            if (type == EntityArgument.NO_ENTITIES_FOUND || type == EntityArgument.NO_PLAYERS_FOUND) {
                return writeCmdArgHeader(out, 0L, 0);
            }
            return writeCmdArgHeader(out, -1L, 0);
        }
        return encodeCommandArgEntities(found, out, outCap);
    }

    /** Encodes non-removed entities with positive IDs as {@code liveEntityId}s, returning total bytes written. */
    static int encodeCommandArgEntities(
        List<? extends net.minecraft.world.entity.Entity> found, byte[] out, int outCap
    ) {
        if (found == null || found.isEmpty()) {
            return writeCmdArgHeader(out, 0L, 0);
        }
        int hdr = com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_RESP_HDR_BYTES;
        int maxCopy = Math.min(Math.max(0, (outCap - hdr) / 8),
            com.marrow.hostcore.ServerPolicyCodec.COMMAND_ARG_ENTITIES_MAX);
        long total = 0L;
        int copied = 0;
        for (int i = 0, n = found.size(); i < n; i++) {
            net.minecraft.world.entity.Entity e = found.get(i);
            if (e == null || e.isRemoved() || e.getId() <= 0) {
                continue;
            }
            total++;
            if (copied < maxCopy) {
                com.marrow.hostcore.HostCallCodec.putLe64(out, hdr + copied * 8, Mc264Adapter.liveEntityId(e.getId()));
                copied++;
            }
        }
        writeCmdArgHeader(out, total, copied);
        return hdr + copied * 8;
    }

    /** Returns {@code true} when {@code command}'s leading root was registered into server Brigadier. */
    static boolean isRegisteredServerRoot(String command) {
        java.util.Set<String> roots = registeredServerRoots;
        if (roots.isEmpty()) return false;
        return roots.contains(CommandTreeCodec.extractRoot(command));
    }

    static boolean shouldAttachSuggestionProvider(NodeDef nd) {
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return false;
        }
        return !nd.suggestions().isEmpty()
            || nd.suggest() != CommandTreeCodec.SUGGEST_NONE
            || CommandTreeCodec.supportsDynamicSuggestions(nd.kind());
    }

    /** Extracted current argument prefix and whether the sender opened a quoted string literal. */
    record SuggestPrefix(String text, boolean quoted) {}

    @FunctionalInterface
    interface DynamicSuggestInvoker {
        List<String> invoke(String ownerMod, String commandPath, String argName, String prefix, boolean quoted, int playerId, int permLevel);
    }

    static SuggestPrefix extractSuggestPrefix(String remaining, int argKind) {
        if (remaining == null || remaining.isEmpty()) {
            return new SuggestPrefix("", false);
        }
        if (argKind == CommandTreeCodec.KIND_STRING) {
            char first = remaining.charAt(0);
            if (first == '"' || first == '\'') {
                StringBuilder sb = new StringBuilder(remaining.length() - 1);
                boolean esc = false;
                for (int i = 1; i < remaining.length(); i++) {
                    char c = remaining.charAt(i);
                    if (esc) {
                        sb.append(c);
                        esc = false;
                    } else if (c == '\\') {
                        esc = true;
                    } else if (c == first && i == remaining.length() - 1) {
                        break;
                    } else {
                        sb.append(c);
                    }
                }
                return new SuggestPrefix(sb.toString(), true);
            }
        }
        return new SuggestPrefix(remaining, false);
    }

    static CompletableFuture<Suggestions> buildDynamicSuggestions(
        List<String> words,
        int argKind,
        boolean quoted,
        SuggestionsBuilder builder
    ) {
        if (words == null || words.isEmpty()) {
            return builder.buildFuture();
        }
        for (String w : words) {
            if (w == null || w.isEmpty()) continue;
            if (argKind == CommandTreeCodec.KIND_STRING) {
                String escaped = com.mojang.brigadier.arguments.StringArgumentType.escapeIfRequired(w);
                if (quoted && !escaped.startsWith("\"")) {
                    escaped = "\"" + escaped + "\"";
                }
                builder.suggest(escaped);
            } else {
                builder.suggest(w);
            }
        }
        return builder.buildFuture();
    }

    static Permission permissionForLevel(int permLevel) {
        return switch (permLevel) {
            case 1 -> Permissions.COMMANDS_MODERATOR;
            case 2 -> Permissions.COMMANDS_GAMEMASTER;
            case 3 -> Permissions.COMMANDS_ADMIN;
            case 4 -> Permissions.COMMANDS_OWNER;
            default -> null;
        };
    }

    static int permissionLevelOf(net.minecraft.server.permissions.PermissionSet perms) {
        if (perms == null) return 0;
        return perms.hasPermission(Permissions.COMMANDS_OWNER) ? 4
            : perms.hasPermission(Permissions.COMMANDS_ADMIN) ? 3
            : perms.hasPermission(Permissions.COMMANDS_GAMEMASTER) ? 2
            : perms.hasPermission(Permissions.COMMANDS_MODERATOR) ? 1
            : 0;
    }

    static boolean isAuthorizedAndConnected(SuggestionContext source, int requiredPerm) {
        if (source == null) {
            return false;
        }
        net.minecraft.server.permissions.PermissionSet perms;
        if (source.entity() instanceof ServerPlayer sp) {
            if (sp.hasDisconnected() || sp.isRemoved()) {
                return false;
            }
            perms = sp.permissions();
        } else {
            perms = source.permissions();
        }
        if (requiredPerm <= 0) {
            return true;
        }
        Permission req = permissionForLevel(Math.min(4, requiredPerm));
        return req == null || (perms != null && new PermissionCheck.Require(req).check(perms));
    }

    static CompletableFuture<Suggestions> suggestWithDynamicHook(
        CommandSuggestions store,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        String argName,
        int argKind,
        int playerId,
        int senderPerm,
        java.util.function.BooleanSupplier authAndConnected,
        DynamicSuggestInvoker invoker,
        List<String> staticSugs,
        int suggestSource,
        MinecraftServer srv,
        SuggestionContext source,
        SuggestionsBuilder builder,
        long nowNs
    ) {
        if (!authAndConnected.getAsBoolean()) {
            return Suggestions.empty();
        }
        if (store != null && !store.tryAcquireDynamicSuggest(playerId, nowNs)) {
            return Suggestions.empty();
        }
        SuggestPrefix pfx = extractSuggestPrefix(builder.getRemaining(), argKind);
        List<String> reply = invoker.invoke(ownerMod, parentPath, argName, pfx.text(), pfx.quoted(), playerId, senderPerm);
        if (!authAndConnected.getAsBoolean()) {
            return Suggestions.empty();
        }
        if (reply != null) {
            return buildDynamicSuggestions(reply, argKind, pfx.quoted(), builder);
        }
        return suggestForNodeWithPlayer(
            store, CommandTreeCodec.SIDE_SERVER, ownerMod, canonicalRoot, parentPath, argName,
            staticSugs, suggestSource, playerId, srv, source, builder);
    }

    static CompletableFuture<Suggestions> suggestForServerNode(
        HostCoreRuntime rt,
        CommandSuggestions store,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        String argName,
        int argKind,
        int requiredPerm,
        List<String> staticSugs,
        int suggestSource,
        MinecraftServer srv,
        SuggestionContext source,
        SuggestionsBuilder builder
    ) {
        if (rt == null || srv == null || !srv.isSameThread()
            || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_COMMAND_SUGGEST)) {
            return suggestForNode(store, CommandTreeCodec.SIDE_SERVER, ownerMod, canonicalRoot,
                parentPath, argName, staticSugs, suggestSource, srv, source, builder);
        }
        int playerId = 0;
        net.minecraft.server.permissions.PermissionSet perms = source != null ? source.permissions() : null;
        if (source != null && source.entity() instanceof ServerPlayer sp) {
            playerId = sp.getId();
            perms = sp.permissions();
        }
        int senderPerm = permissionLevelOf(perms);
        return suggestWithDynamicHook(
            store, ownerMod, canonicalRoot, parentPath, argName, argKind,
            playerId, senderPerm,
            () -> isAuthorizedAndConnected(source, requiredPerm),
            rt::dispatchCommandSuggest,
            staticSugs, suggestSource, srv, source, builder, System.nanoTime());
    }

    /**
     * Answers Brigadier tab completion directly from the host's cached {@link CommandSuggestions},
     * falling back to static manifest {@code suggestions} and built-in {@code suggest} sources.
     * Never invokes native or mod code.
     */
    static CompletableFuture<Suggestions> suggestForNode(
        CommandSuggestions store,
        int side,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        String argName,
        List<String> staticSugs,
        int suggestSource,
        MinecraftServer srv,
        SuggestionContext source,
        SuggestionsBuilder builder
    ) {
        int playerId = 0;
        if (side == CommandTreeCodec.SIDE_SERVER && source != null && source.entity() instanceof ServerPlayer sp) {
            playerId = sp.getId();
        }
        return suggestForNodeWithPlayer(
            store, side, ownerMod, canonicalRoot, parentPath, argName,
            staticSugs, suggestSource, playerId, srv, source, builder);
    }

    static CompletableFuture<Suggestions> suggestForNodeWithPlayer(
        CommandSuggestions store,
        int side,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        String argName,
        List<String> staticSugs,
        int suggestSource,
        int playerId,
        MinecraftServer srv,
        SuggestionContext source,
        SuggestionsBuilder builder
    ) {
        if (store != null) {
            List<String> dyn = store.resolve(side, ownerMod, canonicalRoot, parentPath, argName, playerId);
            if (dyn != null) {
                return SuggestionContext.suggest(dyn, builder);
            }
        }
        if (suggestSource == CommandTreeCodec.SUGGEST_NONE) {
            return staticSugs.isEmpty() ? builder.buildFuture() : SuggestionContext.suggest(staticSugs, builder);
        }
        if (!staticSugs.isEmpty()) {
            SuggestionContext.suggest(staticSugs, builder);
        }
        return switch (suggestSource) {
            case CommandTreeCodec.SUGGEST_ITEMS ->
                SuggestionContext.suggestResource(BuiltInRegistries.ITEM.keySet(), builder);
            case CommandTreeCodec.SUGGEST_ENTITIES ->
                SuggestionContext.suggestResource(BuiltInRegistries.ENTITY_TYPE.keySet(), builder);
            case CommandTreeCodec.SUGGEST_BLOCKS ->
                SuggestionContext.suggestResource(BuiltInRegistries.BLOCK.keySet(), builder);
            case CommandTreeCodec.SUGGEST_PLAYERS -> {
                Collection<String> names = source != null
                    ? source.onlinePlayerNames()
                    : (srv != null ? List.of(srv.getPlayerNames()) : List.of());
                yield SuggestionContext.suggest(names, builder);
            }
            default -> builder.buildFuture();
        };
    }

    private static int executeServer(CommandContext<CommandSourceStack> ctx) {
        String input = ctx.getInput();
        int start = 0;
        List<ParsedCommandNode<CommandSourceStack>> parsed = ctx.getNodes();
        if (parsed != null && !parsed.isEmpty()) {
            start = Math.max(0, Math.min(input.length(), parsed.get(0).getRange().getStart()));
        } else {
            start = Math.max(0, Math.min(input.length(), ctx.getRange().getStart()));
        }
        String sub = Commands.trimOptionalPrefix(input.substring(start));
        boolean prev = isInBrigadierExec();
        IN_BRIGADIER_EXEC.set(Boolean.TRUE);
        pushServerContext(ctx);
        try {
            return Mc264Adapter.onCommand(ctx.getSource(), sub) ? 1 : 0;
        } finally {
            popServerContext();
            IN_BRIGADIER_EXEC.set(prev);
        }
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildServerLiteral(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String nameOverride,
        String ownerMod,
        String canonicalRoot,
        String nodePath,
        int parentPerm,
        HostCoreRuntime rt,
        CommandSuggestions store
    ) {
        NodeDef nd = nodes.get(idx);
        int effPerm = Math.max(parentPerm, nd.permLevel());
        LiteralArgumentBuilder<CommandSourceStack> b = Commands.literal(nameOverride);
        applyServerPerm(b, nd.permLevel());
        if (nd.executable()) {
            b.executes(Mc264Brigadier::executeServer);
        }
        for (int ci : children.get(idx)) {
            b.then(buildServerNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, effPerm, rt, store));
        }
        return b;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentBuilder<CommandSourceStack, ?> buildServerNode(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        int parentPerm,
        HostCoreRuntime rt,
        CommandSuggestions store
    ) {
        NodeDef nd = nodes.get(idx);
        String nodePath = parentPath + " " + nd.name();
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return buildServerLiteral(nodes, children, idx, nd.name(), ownerMod, canonicalRoot, nodePath, parentPerm, rt, store);
        }
        final int effPerm = Math.max(parentPerm, nd.permLevel());
        RequiredArgumentBuilder b = Commands.argument(nd.name(), (ArgumentType) toArgumentType(nd));
        applyServerPerm(b, nd.permLevel());
        if (shouldAttachSuggestionProvider(nd)) {
            final String argName = nd.name();
            final int argKind = nd.kind();
            final List<String> sugs = nd.suggestions();
            final int suggestSrc = nd.suggest();
            b.suggests(SuggestionProviders.serverOnly((srv, ctx, builder) ->
                suggestForServerNode(rt, store, ownerMod, canonicalRoot,
                    parentPath, argName, argKind, effPerm, sugs, suggestSrc, srv, ctx.getSource(), builder)));
        }
        if (nd.executable()) {
            b.executes(Mc264Brigadier::executeServer);
        }
        for (int ci : children.get(idx)) {
            b.then(buildServerNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, effPerm, rt, store));
        }
        return b;
    }

    private static LiteralArgumentBuilder<SuggestionContext> buildClientLiteral(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String nameOverride,
        String ownerMod,
        String canonicalRoot,
        String nodePath,
        CommandSuggestions store,
        PermissionProviderCheck<SuggestionContext> restricted
    ) {
        NodeDef nd = nodes.get(idx);
        LiteralArgumentBuilder<SuggestionContext> b = LiteralArgumentBuilder.<SuggestionContext>literal(nameOverride)
            .requires(restricted);
        if (nd.executable()) {
            b.executes(CLIENT_NOOP);
        }
        for (int ci : children.get(idx)) {
            b.then(buildClientNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, store, restricted));
        }
        return b;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentBuilder<SuggestionContext, ?> buildClientNode(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        CommandSuggestions store,
        PermissionProviderCheck<SuggestionContext> restricted
    ) {
        NodeDef nd = nodes.get(idx);
        String nodePath = parentPath + " " + nd.name();
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return buildClientLiteral(
                nodes, children, idx, nd.name(), ownerMod, canonicalRoot, nodePath, store, restricted);
        }
        RequiredArgumentBuilder b = RequiredArgumentBuilder.argument(nd.name(), (ArgumentType) toArgumentType(nd));
        b.requires(restricted);
        if (shouldAttachSuggestionProvider(nd)) {
            final String argName = nd.name();
            final List<String> sugs = nd.suggestions();
            final int suggestSrc = nd.suggest();
            b.suggests((ctx, builder) -> {
                Object rawSrc = ctx.getSource();
                SuggestionContext src = rawSrc instanceof SuggestionContext sc ? sc : null;
                return suggestForNode(store, CommandTreeCodec.SIDE_CLIENT, ownerMod, canonicalRoot,
                    parentPath, argName, sugs, suggestSrc, null, src, builder);
            });
        }
        if (nd.executable()) {
            b.executes(CLIENT_NOOP);
        }
        for (int ci : children.get(idx)) {
            b.then(buildClientNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, store, restricted));
        }
        return b;
    }

    private static void applyServerPerm(ArgumentBuilder<CommandSourceStack, ?> b, int permLevel) {
        Permission p = switch (permLevel) {
            case 1 -> Permissions.COMMANDS_MODERATOR;
            case 2 -> Permissions.COMMANDS_GAMEMASTER;
            case 3 -> Permissions.COMMANDS_ADMIN;
            case 4 -> Permissions.COMMANDS_OWNER;
            default -> null;
        };
        if (p != null) {
            b.requires(Commands.hasPermission(new PermissionCheck.Require(p)));
        }
    }

    static ArgumentType<?> toArgumentType(NodeDef nd) {
        return switch (nd.kind()) {
            case CommandTreeCodec.KIND_BOOL -> BooleanArgument.bool();
            case CommandTreeCodec.KIND_INT -> {
                int lo = nd.hasMin() ? (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, nd.minLong())) : Integer.MIN_VALUE;
                int hi = nd.hasMax() ? (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, nd.maxLong())) : Integer.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? IntegerArgument.integer(lo, hi) : IntegerArgument.integer();
            }
            case CommandTreeCodec.KIND_LONG -> {
                long lo = nd.hasMin() ? nd.minLong() : Long.MIN_VALUE;
                long hi = nd.hasMax() ? nd.maxLong() : Long.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? LongArgument.longArg(lo, hi) : LongArgument.longArg();
            }
            case CommandTreeCodec.KIND_FLOAT -> {
                float lo = nd.hasMin() ? (float) Math.max(-Float.MAX_VALUE, Math.min(Float.MAX_VALUE, nd.minDouble())) : -Float.MAX_VALUE;
                float hi = nd.hasMax() ? (float) Math.max(-Float.MAX_VALUE, Math.min(Float.MAX_VALUE, nd.maxDouble())) : Float.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? FloatArgument.floatArg(lo, hi) : FloatArgument.floatArg();
            }
            case CommandTreeCodec.KIND_DOUBLE -> {
                double lo = nd.hasMin() ? nd.minDouble() : -Double.MAX_VALUE;
                double hi = nd.hasMax() ? nd.maxDouble() : Double.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? DoubleArgument.doubleArg(lo, hi) : DoubleArgument.doubleArg();
            }
            case CommandTreeCodec.KIND_WORD -> StringArgument.word();
            case CommandTreeCodec.KIND_STRING -> StringArgument.string();
            case CommandTreeCodec.KIND_GREEDY -> StringArgument.greedyString();
            case CommandTreeCodec.KIND_IDENT -> IdentifierArgument.id();
            case CommandTreeCodec.KIND_BLOCK_POS -> BlockPosArgument.blockPos();
            case CommandTreeCodec.KIND_VEC3 -> Vec3Argument.vec3();
            case CommandTreeCodec.KIND_PLAYER -> EntityArgument.player();
            case CommandTreeCodec.KIND_PLAYERS -> EntityArgument.players();
            case CommandTreeCodec.KIND_ENTITY -> EntityArgument.entity();
            case CommandTreeCodec.KIND_ENTITIES -> EntityArgument.entities();
            case CommandTreeCodec.KIND_UUID -> UuidArgument.uuid();
            default -> StringArgument.word();
        };
    }

    private static List<List<Integer>> buildChildren(List<NodeDef> nodes) {
        List<List<Integer>> out = new ArrayList<>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) out.add(new ArrayList<>());
        for (int i = 1; i < nodes.size(); i++) {
            out.get(nodes.get(i).parent()).add(i);
        }
        return out;
    }
}
