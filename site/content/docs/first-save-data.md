---
title: Saved world data
description: Persist per-world and per-player binary data with marrow/save: MTLV v1 tagged envelopes, BLAKE3 BlobFrame snapshots, torn-write WalLog replay, SchemaPlan migrations, and zero NBT chunk limits.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Save per-world kiln counters and per-player spark totals with `marrow/save`. Every snapshot carries a 72-byte `BlobFrame` header (CRC-32 + BLAKE3-256), incremental edits go through a crash-safe `WalLog`, and `SchemaPlan` upgrades older versions cleanly with zero NBT chunk limits. Send `save_world` and `reload_world` via `marrow drive act` to confirm every bit survives.

## 1. Where every file lives {#files}

`marrow/save` works on pure byte buffers, so your mod needs **no** `.Fs` host capability.

:::files
- `ember/`
  - `marrow.blood` Grant `caps: [.WorldRead, .WorldWrite, .Save]` and `hooks: [.WorldLoad, .WorldSave]` for live persistence (no `.Fs` needed; `.Machine` alone does not grant `marrow.Save`)
  - `package.blood` Add `marrow`, `save`, and `wire` deps (`caps: []`)
  - `storage.blood` Pure `BlobFrame`, `WalLog`, and `SchemaMigrator` v1 to v2 upgrade
  - `persist.blood` Wires `storage.blood` to `marrow.Save` (`load_blob`, `save_blob`, `mark_dirty`) on `on_world_load` and `on_world_save`
  - `storage_tests.blood` Bit-for-bit round-trip, flipped-byte error, torn WAL, migration
  - `persist_tests.blood` `SimHost` test for failed-write retry and reload after dropping in-memory state
:::

## 2. Encode snapshots, WAL entries, and migrations {#code}

`save.encode_blob` writes a 72-byte header with a CRC-32 header checksum and a 32-byte BLAKE3 digest. When `compress` is `true`, it stores raw DEFLATE only when strictly smaller. For forward- and backward-compatible structured fields without brittle positional offsets, wrap records inside an `MTLV` v1 envelope (`packages/core/save/tlv.blood`: `8 B` header `"MTLV"` + `version: 1` + caller `schema_ver`, tagged `(tag: u16, wire_type: u8, payload)` fields up to `TLV_MAX_DEPTH = 32`, optional `End` sentinel, and a trailing `4 B` IEEE CRC-32 footer via `save.SaveWriter` / `save.SaveReader`). On reload, `save.wal_replay` reads every valid entry and stops at `valid_bytes` if a power loss truncated the tail. In SDK v3, `marrow.Save` (`save_blob`, `load_blob`, `mark_dirty`, `cfg_get`, `cfg_set`, `cfg_flush`) persists opaque bytes with zero `.Fs` capability.

```blood title=ember/storage.blood
namespace ember

/// Unique 64-bit schema hash for per-world Ember data ("EMBWLD01").
pub const WORLD_SCHEMA_HASH: u64 = 0x454D_4257_4C44_3031u64

/// Current binary layout version for `WorldEmberData`.
pub const WORLD_SCHEMA_VERSION: u32 = 2u32

/// Migration step ID upgrading layout v1 (12 bytes) to v2 (16 bytes).
pub const STEP_V1_TO_V2: u32 = 102u32

/// WAL record kind for an incremental per-world counter delta.
pub const WAL_KIND_WORLD_DELTA: u16 = 1u16

/// WAL record kind for an incremental per-player spark update.
pub const WAL_KIND_PLAYER_SPARK: u16 = 2u16

/// Enable raw DEFLATE compression on snapshots when strictly smaller.
pub const COMPRESS_SNAPSHOTS: bool = false

/// Per-world persisted Ember kiln state (16 bytes in v2).
@derive(Copy, Eq)
pub struct WorldEmberData {
    /// Total items smelted across all kilns in this world.
    pub total_smelted: u64
    /// Current aggregate kiln heat level.
    pub kiln_heat: u32
    /// Highest recorded kiln heat (added in schema v2).
    pub peak_heat: u32
}

/// Per-player persisted Ember spark total (12 bytes).
@derive(Copy, Eq)
pub struct PlayerEmberData {
    /// Server-assigned player identifier.
    pub player_id: u32
    /// Lifetime sparks earned by this player.
    pub sparks_earned: u64
}

/// Encodes `data` inside an authenticated `save.BlobFrame`.
pub fn encode_world_snapshot(data: WorldEmberData) -> Vec<u8> {
    let raw: [u8; 16] = [0u8; 16]
    wire.put_u64_le(mut raw, 0u64, data.total_smelted)
    wire.put_u32_le(mut raw, 8u64, data.kiln_heat)
    wire.put_u32_le(mut raw, 12u64, data.peak_heat)
    save.encode_blob(WORLD_SCHEMA_HASH, WORLD_SCHEMA_VERSION, raw, COMPRESS_SNAPSHOTS)
}

/// Appends a per-player spark record to a crash-safe `save.WalLog`.
pub fn append_player_wal(mut log: save.WalLog, seq: u64, player: PlayerEmberData) {
    let raw: [u8; 12] = [0u8; 12]
    wire.put_u32_le(mut raw, 0u64, player.player_id)
    wire.put_u64_le(mut raw, 4u64, player.sparks_earned)
    log.append(seq, WAL_KIND_PLAYER_SPARK, raw)
}

/// Builds and validates the linear migration chain up to `WORLD_SCHEMA_VERSION`.
pub fn world_migrator() -> save.SchemaMigrator fails { save.SaveError } {
    let m: save.SchemaMigrator = save.SchemaMigrator.new()
    m.add_step(1u32, 2u32, STEP_V1_TO_V2)
    m.validate_chain()?
    m
}

/// Decodes a world snapshot and applies any planned `SchemaPlan` steps.
pub fn decode_world_snapshot(blob_bytes: [u8]) -> WorldEmberData fails { save.SaveError } {
    let dec: save.DecodedBlob = save.decode_blob(blob_bytes, 4096u32)?
    if dec.schema_hash != WORLD_SCHEMA_HASH {
        fail save.SaveError.BadMagic
    }
    let m: save.SchemaMigrator = world_migrator()?
    let plan: save.SchemaPlan = m.plan(dec.schema_version, WORLD_SCHEMA_VERSION)?
    let p: [u8] = dec.payload.view_of()

    if plan.len() == 0u64 {
        if p.len() != 16u64 {
            fail save.SaveError.Truncated
        }
        return WorldEmberData {
            total_smelted: wire.get_u64_le(p, 0u64)
            kiln_heat: wire.get_u32_le(p, 8u64)
            peak_heat: wire.get_u32_le(p, 12u64)
        }
    }

    // Apply v1 -> v2: seed peak_heat from kiln_heat.
    if p.len() != 12u64 {
        fail save.SaveError.Truncated
    }
    let heat: u32 = wire.get_u32_le(p, 8u64)
    WorldEmberData {
        total_smelted: wire.get_u64_le(p, 0u64)
        kiln_heat: heat
        peak_heat: heat
    }
}
```

:::details Show storage_tests.blood (BLAKE3, torn WAL, v1 -> v2 migration)
```blood title=ember/storage_tests.blood
namespace ember

test "blob round-trip, tamper rejection, torn WAL recovery, and v1 migration" {
    let state: WorldEmberData = WorldEmberData {
        total_smelted: 12u64
        kiln_heat: 900u32
        peak_heat: 1400u32
    }
    let bytes: Vec<u8> = encode_world_snapshot(state)
    let hdr_res: Result<save.BlobFrame, save.SaveError> = try save.inspect_blob(bytes.view_of())
    assert hdr_res is .Ok(_)

    let ok_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(bytes.view_of())
    match ok_res {
        .Ok { value } => assert value == state,
        .Err { error } => {
            let _ = error
            assert false
        },
    }

    // Flip one payload byte -> BLAKE3 mismatch fails BadChecksum.
    let bad: Vec<u8> = encode_world_snapshot(state)
    bad[save.BLOB_HEADER_BYTES] = bad[save.BLOB_HEADER_BYTES] ^ 0x01u8
    let bad_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(bad.view_of())
    match bad_res {
        .Ok { value } => {
            let _ = value
            assert false
        },
        .Err { error } => assert error == save.SaveError.BadChecksum,
    }

    // Torn WAL tail drops only the unfinished record.
    let wal: save.WalLog = save.WalLog.new()
    append_player_wal(mut wal, 1u64, PlayerEmberData { player_id: 7u32, sparks_earned: 50u64 })
    let good_len: u64 = wal.len()
    append_player_wal(mut wal, 2u64, PlayerEmberData { player_id: 7u32, sparks_earned: 99u64 })
    let raw_wal: [u8] = wal.as_bytes()
    let replay: save.WalReplay = save.wal_replay(raw_wal[0u64..(raw_wal.len() - 5u64)])
    assert replay.entries.len() == 1u64
    assert replay.valid_bytes == good_len
    assert replay.truncated_tail

    // Migrate a legacy v1 blob (12 bytes) to v2.
    let v1_raw: [u8; 12] = [0u8; 12]
    wire.put_u64_le(mut v1_raw, 0u64, 4u64)
    wire.put_u32_le(mut v1_raw, 8u64, 650u32)
    let v1_blob: Vec<u8> = save.encode_blob(WORLD_SCHEMA_HASH, 1u32, v1_raw, false)
    let mig_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(v1_blob.view_of())
    match mig_res {
        .Ok { value } => {
            assert value.total_smelted == 4u64
            assert value.peak_heat == 650u32
        },
        .Err { error } => {
            let _ = error
            assert false
        },
    }
}
```
:::

### Persist the snapshot and WAL with `marrow.Save` {#persist}

`storage.blood` only encodes and decodes bytes in memory. To survive a save and reload, grant `.Save` (which unlocks `marrow.Save`; `.Machine` alone does not) and wire `on_world_load` and `on_world_save` in `ember/persist.blood`. Subscribing to `.WorldLoad` requires `.WorldRead`, and subscribing to `.WorldSave` requires `.WorldWrite` (which also grants `marrow.Save`; mods that only call `Save.save_blob` from `.ServerTick` or `.Shutdown` need only `.Save`). If you only want to run the pure codec test in `storage_tests.blood`, leave `hooks: []`.

Check `Save.load_blob`'s return value carefully:

- **`-1` (confirmed absent):** the host checked the world save and this key does not exist yet. Only this case should initialize a fresh default world.
- **`<= -2` (unavailable or error):** read, transport, truncation, or capability error, or the host has not finished reading the world's save files yet. Wait/retry or surface an error and set `load_blocked = true` so `on_world_save` never overwrites existing data on disk.
- **`>= 0` (total byte length):** probe with an empty slice, allocate `total` bytes (bounded by your own cap and `BMOD_MAX_RESP_BYTES - 12`), and read again.

```blood title=ember/persist.blood
namespace ember

/// Stable `marrow.Save` key for the per-world `WorldEmberData` snapshot.
pub const WORLD_BLOB_KEY: u64 = WORLD_SCHEMA_HASH

/// Stable `marrow.Save` key for the per-player `save.WalLog` ("EMBWAL01").
pub const PLAYER_WAL_BLOB_KEY: u64 = 0x454D_4257_414C_3031u64

/// Upper bound on a single persisted snapshot or WAL blob in this guide.
pub const MAX_SAVE_BLOB_BYTES: u64 = 65_536u64

/// Result of probing and reading one `marrow.Save` blob.
pub enum BlobRead {
    /// Host confirmed the key is absent (`load_blob` returned `-1`).
    Missing
    /// Full payload bytes read cleanly.
    Present { pub bytes: Vec<u8> }
    /// Host could not read the blob yet or returned an error (`<= -2` or oversized).
    Unavailable { pub code: i64 }
}

/// Live server-side Ember state paired with its dirty and load-guard flags.
pub struct EmberSaveState {
    /// Current per-world kiln counters.
    pub world: WorldEmberData
    /// Pending and persisted per-player spark WAL records.
    pub player_wal: save.WalLog
    /// `true` when in-memory edits have not yet been accepted by `Save.save_blob`.
    pub dirty: bool
    /// `true` when the last `on_world_load` failed (`<= -2` or corrupt); blocks overwriting disk.
    pub load_blocked: bool
}

/// Returns a fresh, zeroed `EmberSaveState` for a confirmed-new world.
pub fn EmberSaveState.empty() -> EmberSaveState {
    EmberSaveState {
        world: WorldEmberData { total_smelted: 0u64, kiln_heat: 0u32, peak_heat: 0u32 }
        player_wal: save.WalLog.new()
        dirty: false
        load_blocked: false
    }
}

/// Probes `key` and reads the full blob, distinguishing confirmed-absent (`-1`)
/// from unavailable/error (`<= -2`).
pub fn read_blob_exact(key: u64, max_bytes: u64) -> BlobRead needs { marrow.Save } {
    let probe: [u8; 0] = []
    let total: i64 = marrow.Save.load_blob(key, mut probe)
    if total == -1i64 {
        return .Missing
    }
    if total < -1i64 {
        return .Unavailable { code: total }
    }
    let len: u64 = total.to_u64()
    if len > max_bytes {
        return .Unavailable { code: -2i64 }
    }
    let buf: Vec<u8> = Vec.filled<u8>(len, 0u8)
    let got: i64 = marrow.Save.load_blob(key, mut buf.view_of_mut())
    if got != total {
        return .Unavailable { code: if got < -1i64 { got } else { -2i64 } }
    }
    .Present { bytes: move buf }
}

/// Loads the world snapshot and replays the player WAL from `marrow.Save`.
/// Initializes defaults only when `load_blob` returns `-1` (confirmed absent).
pub fn load_ember_state() -> Result<EmberSaveState, str> needs { marrow.Save } {
    let st: EmberSaveState = EmberSaveState.empty()
    match read_blob_exact(WORLD_BLOB_KEY, 4096u64 + save.BLOB_HEADER_BYTES) {
        .Missing => {},
        .Unavailable { code } => return .Err("world blob unavailable (code ${code}); keeping saves untouched"),
        .Present { bytes } => {
            match (try decode_world_snapshot(bytes.view_of())) {
                .Ok { value } => { st.world = value },
                .Err { .. } => return .Err("world blob failed checksum or migration"),
            }
        },
    }
    match read_blob_exact(PLAYER_WAL_BLOB_KEY, MAX_SAVE_BLOB_BYTES) {
        .Missing => {},
        .Unavailable { code } => return .Err("player WAL unavailable (code ${code}); keeping saves untouched"),
        .Present { bytes } => {
            let replay: save.WalReplay = save.wal_replay(bytes.view_of())
            if replay.has_corruption {
                return .Err("player WAL failed CRC-32 validation")
            }
            let rebuilt: save.WalLog = save.WalLog.with_capacity(replay.valid_bytes)
            let i: u64 = 0u64
            while i < replay.entries.len() {
                let e: save.WalEntry = replay.entries[i]
                rebuilt.append_flags(e.seq, e.kind, e.flags, e.payload.view_of())
                i += 1u64
            }
            st.player_wal = move rebuilt
            if replay.truncated_tail {
                st.dirty = true
            }
        },
    }
    .Ok(move st)
}

/// Writes dirty world and player WAL blobs via `marrow.Save.save_blob`.
/// Retains `st.dirty = true` and all in-memory edits if either write is refused.
pub fn flush_ember_state(mut st: EmberSaveState) -> bool needs { marrow.Save } {
    if st.load_blocked {
        return false
    }
    if !st.dirty {
        return true
    }
    let snap: Vec<u8> = encode_world_snapshot(st.world)
    if !marrow.Save.save_blob(WORLD_BLOB_KEY, snap.view_of()) {
        return false
    }
    if !marrow.Save.save_blob(PLAYER_WAL_BLOB_KEY, st.player_wal.as_bytes()) {
        return false
    }
    st.dirty = false
    marrow.Save.mark_dirty()
    true
}

/// `.WorldLoad` hook: restores persisted state from `marrow.Save` before gameplay runs.
pub fn on_world_load() needs { marrow.Core, marrow.Save } {
    let .Some(lease) = marrow.state_claim<EmberSaveState>(|| EmberSaveState.empty()) else {
        return
    }
    match load_ember_state() {
        .Ok { value } => { lease.value = move value },
        .Err { error } => {
            lease.value.load_blocked = true
            marrow.Core.log(.Warn, "ember: ${error}")
        },
    }
    marrow.state_release<EmberSaveState>(move lease)
}

/// `.WorldSave` hook: flushes pending edits; keeps them dirty for retry if refused.
pub fn on_world_save() needs { marrow.Core, marrow.Save } {
    let .Ready { lease } = marrow.state_try_claim<EmberSaveState>() else {
        return
    }
    if !flush_ember_state(mut lease.value) && lease.value.dirty {
        marrow.Core.log(.Warn, "ember: save_blob refused; retaining dirty state for retry")
    }
    marrow.state_release<EmberSaveState>(move lease)
}
```

:::details Show marrow.blood, package.blood, and persist_tests.blood
```blood title="ember/marrow.blood, package.blood, and persist_tests.blood"
// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Server
    mc: ["26.4.1"]
    caps: [.WorldRead, .WorldWrite, .Save]
    hooks: [.WorldLoad, .WorldSave]
    deps: []
}

// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "save", caps: [] },
        Dep { name: "wire", caps: [] },
    ]
}

// ember/persist_tests.blood
namespace ember

test "persists snapshot and WAL across dropped in-memory state and retries failed writes" {
    let sim = marrow.sim_new()
    defer marrow.sim_close(move sim)

    provide { marrow.SimHost(sim) } {
        // Confirmed-absent (-1) starts a fresh zeroed world.
        on_world_load()
        let .Ready { lease } = marrow.state_try_claim<EmberSaveState>() else { assert false; return }
        assert !lease.value.load_blocked && lease.value.world.total_smelted == 0u64
        lease.value.world = WorldEmberData { total_smelted: 12u64, kiln_heat: 900u32, peak_heat: 1400u32 }
        append_player_wal(mut lease.value.player_wal, 1u64, PlayerEmberData { player_id: 7u32, sparks_earned: 50u64 })
        lease.value.dirty = true
        marrow.state_release<EmberSaveState>(move lease)

        // Failed write keeps edits in memory and leaves dirty = true for retry.
        marrow.sim_set_faults(sim, marrow.SimFaultConfig.fail_next(marrow.SIM_FAULT_SAVE_BLOB, 1u16))
        on_world_save()
        let .Ready { lease: after_fail } = marrow.state_try_claim<EmberSaveState>() else { assert false; return }
        assert after_fail.value.dirty && after_fail.value.world.total_smelted == 12u64
        marrow.state_release<EmberSaveState>(move after_fail)

        // Retry succeeds and clears dirty.
        on_world_save()
        let .Ready { lease: after_ok } = marrow.state_try_claim<EmberSaveState>() else { assert false; return }
        assert !after_ok.value.dirty
        marrow.state_release<EmberSaveState>(move after_ok)

        // Drop all in-memory state so on_world_load must restore from marrow.Save.
        marrow.state_drop<EmberSaveState>()
        on_world_load()
        let .Ready { lease: restored } = marrow.state_try_claim<EmberSaveState>() else { assert false; return }
        assert !restored.value.load_blocked
        assert restored.value.world == WorldEmberData { total_smelted: 12u64, kiln_heat: 900u32, peak_heat: 1400u32 }
        let replay: save.WalReplay = save.wal_replay(restored.value.player_wal.as_bytes())
        assert replay.entries.len() == 1u64
        assert replay.entries[0u64].kind == WAL_KIND_PLAYER_SPARK
        assert wire.get_u32_le(replay.entries[0u64].payload.view_of(), 0u64) == 7u32
        assert wire.get_u64_le(replay.entries[0u64].payload.view_of(), 4u64) == 50u64
        marrow.state_release<EmberSaveState>(move restored)
        marrow.state_drop<EmberSaveState>()
    }
}
```
:::

## 3. Test and fuse {#build}

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Hot-reload compression with marrow dev {#tweak}

With `marrow dev ember` running, toggle `COMPRESS_SNAPSHOTS` to `true` and save. Large snapshots shrink automatically while tiny ones stay uncompressed.

```blood title=ember/storage.blood
// Before:
// pub const COMPRESS_SNAPSHOTS: bool = false
// After:
pub const COMPRESS_SNAPSHOTS: bool = true
```

## 5. Save and reload the world headlessly {#drive}

The `/ember smelt 12` command and HUD counter below come from the companion [Commands](first-command.md) and [UI](first-ui.md) guides (they are not defined on this page). Once wired to mutate `EmberSaveState` and set `dirty = true`, update the kiln counter, dump state, send `save_world` and `reload_world` via `marrow drive act`, and assert the reloaded counter and HUD match bit-for-bit. To prove the value came from disk rather than memory, restart the server/client process (or check a fresh `on_world_load` after `marrow.state_drop`, as in `persist_tests.blood`).

:::tabs
```sh label=CLI
marrow drive act cmd "/ember smelt 12"
marrow drive state --json | tee state-before.json
marrow drive shot --stage final -o save-before.png
marrow drive act '{"type":"save_world","flush":true}'
marrow drive act '{"type":"reload_world"}'
marrow drive wait --frames 10
marrow drive state --json | tee state-after.json
marrow drive shot --stage final -o save-after.png
```

```json label=MCP
[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/ember smelt 12" } },
  { "tool": "mc_act", "arguments": { "type": "save_world", "flush": true } },
  { "tool": "mc_act", "arguments": { "type": "reload_world" } },
  { "tool": "mc_wait", "arguments": { "frames": 10 } },
  { "tool": "mc_state", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

:::compare
![Schema v1](/media/docs/first-save-data-compare-before.webp)

![Schema v2](/media/docs/first-save-data-compare-after.webp)
:::

Both frames show identical world and player counters after a full save and reload cycle.
