---
title: Headless scripting, video & MCP
description: Drive a real Minecraft client headlessly with deterministic seeds, record frame-locked .mp4 or .mvid clips, diff PNGs, and connect MCP agents.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

Every guide in these docs can be run headlessly without touching your mouse or keyboard. Create a clean world with `marrow arena-init` (defaults to `--preset superflat` and seed `0x6D6172726F77`, ASCII "marrow", `120265299357559`; also supports `--preset default` or `--preset deep_flat` with `--structures` / `--no-structures`), then launch Minecraft with `--agent --headless --seed 0x6D6172726F77` to start Marrow's loopback server on `127.0.0.1` and drive it from the terminal, CI, or an MCP client. On a dedicated server started with `-Dmarrow.server=true -Dmarrow.agent=true`, the loopback control server is polled on every server tick (including while paused by `pause-when-empty-seconds`), and `POST /act` `{"type":"quit"}` halts the server cleanly.

## Physical input and injected actions {#physical-input}

An agent action can test a widget without testing the player's keyboard. On Minecraft 26.4.1 the host translates SDL scancodes, modifiers and mouse buttons into SDK input events. Logical actions still use the player's Minecraft bindings. Use character events for text, not the name of the physical key.

To test a HUD editor, focus it with the keyboard, type, then close it. The host requests native text input only for a visible, enabled field with focus in the current HUD. A vanilla screen takes precedence. Check that closing the editor restores normal game controls.

## Locked to localhost {#security}

At startup the agent generates a fresh 256-bit Bearer token and writes the bound port to `<gameDir>/.marrow/control.json`. Any request missing the Bearer token, carrying an unexpected `Host` header, or sending a browser `Origin` or `Sec-Fetch-Site` header gets rejected with `403`.

To request a fixed loopback port instead of an OS-assigned ephemeral port, pass `-Dmarrow.agent.port=<0..65535>` to the JVM (or `--agent-port <0..65535>` to `marrow mc-driver`, where `0` selects an ephemeral port). The listener always stays bound to `127.0.0.1`. If the requested port is busy, Marrow falls back to an ephemeral port, writes the actual port to `control.json`, and logs an `AGENT_PORT_FALLBACK` warning to `stderr`, `host_diag`, and `GET /logs`. Invalid port values are rejected with `CONFIG_BAD_AGENT_PORT` (or exit code `2` from `marrow mc-driver`), and unrecognized or blocked `marrow.*` system properties emit an `IGNORED_PROPERTY` warning.

Mod `Core.log` lines and host warnings also reach the game log (`logs/latest.log` via Minecraft's wrapped `stdout` and `stderr`) even when `-Dmarrow.agent=false`. Mod lines print as one sanitized line prefixed with `[Marrow/<mod_id> INFO]`, `[Marrow/<mod_id> WARN]`, or `[Marrow/<mod_id> ERROR]` (up to 1024 chars, capped at 20 lines per second per mod per severity with a suppressed-count warning when the window rolls over). Host warnings print as `[Marrow WARN] <CODE>: <msg>` (capped at 5 lines per 10 seconds per code with a suppressed-count summary). Pass `-Dmarrow.log.level=info|warn|error|off` (default `info`, case-insensitive) to filter mod log lines and host warnings; host `ERROR` and `[bloodstream-zip] ERROR` lines stay visible, and `GET /logs` keeps recording every mod log line when the agent is enabled.

## marrow drive verbs {#verbs}

Under the hood, `marrow/bot` queues structured jobs onto a `BotController` and emits `VirtualInput` frames so your real OS cursor stays free.

| Verb / endpoint | What it does |
|---|---|
| state \[--view \<full\|motion\|screen>\] | Reads live game, camera, clock, and loaded mod state, plus the newest host warning or error of each kind as `host_diag` (`GET /state`). Also reports `client_loaded` and `teleport_pending` (top-level, plus `client.client_loaded`, `client.dropped_world_clicks`, and `server.player.{client_loaded,teleport_pending}`); `client.ready` and `POST /wait {"idle":true}` wait for client load and teleport confirmation. When a local player is present, `client.player` includes `pos`, `eye_height` (finite, non-negative, reflecting sneaking and crawling), `yaw`, `pitch`, `selected_slot`, and `carried`. Pass `GET /state?view=motion` (`marrow drive state --view motion`, or MCP `mc_state` `{"view":"motion"}`) for a fixed compact projection using the exact same field names and values: top-level `frame`, `failed_mods`, `trap_count`, `teleport_pending`, and `dropped_commands`; `client` (`ready`, `screen_class`, `marrow_screen_open`, and `player: {pos, eye_height, yaw, pitch}`); and `server` (`tick` and `player: {alive, health, pos}`). In `view=motion`, `client` is `null` when no client snapshot is present (such as dedicated servers), `server` is `null` when no server snapshot is present (client-only), and `client.player` or `server.player` is `null` on loading screens or when no player is present. Pass `GET /state?view=screen` (`marrow drive state --view screen`, or MCP `mc_state` `{"view":"screen"}`) for a minimal UI projection containing only top-level `frame` and `client` (`screen_class`, `gui_scale`, `gui_size`, and `window_size`, or `null` when no client snapshot is present). `view=full` is an explicit alias for the unchanged default `GET /state`, `player=<name>` selection and `400`/`404` errors work unchanged, and unknown, empty, or duplicate `view` values return `400 {"error":"bad_query"}`. |
| tree | Reads the live semantic `UiNode` tree emitted by Marrow mods (`GET /tree`). |
| act \<json\|shorthand> | Posts any `POST /act` JSON payload (or shorthand: `key <key> [tap\|down\|up\|repeat\|press]`, `click`, `slider`, `toggle`, `cmd`, `chat`, `local-msg`, `reload`). `ok` means queued: a `click`, `slider`, or `text` that no widget takes on the next frame is a warning in `logs`. |
| cmd \[--no-wait\] \[--timeout-ms \<ms>\] \<text> | Submits a slash command via `POST /act` (`"type":"cmd"`). Waits for the server reply by default (`"wait":true`), prints each captured output line (or the full JSON with `--json`), and exits `1` when `success` is `false` without `--json`. Pass `--no-wait` to queue and return immediately. |
| local-msg \[--kind \<system\|debug\|actionbar>\] \<text> | Shows a strictly local client-only message (1 to 1024 UTF-8 bytes, default `system`) via `POST /act` (`"type":"local_msg"`). Never sent to the server, even when starting with `/`; returns HTTP `409` on dedicated servers. |
| goto \<x> \<y> \<z> | Pathfinds to an integer block coordinate using `ai.AStar3D` with stuck detection. |
| look \<yaw> \<pitch> | Turns the player to the given yaw and pitch angles in degrees (or pass `{"type":"look","at":[x,y,z]}` to `act`). Aims from `client.player` and live player view angles when available, so third person and detached cameras do not skew steering. |
| place \<x> \<y> \<z> | Places the held block onto the target integer coordinate (use `cmd "/setblock <x> <y> <z> <id>"` for a specific block). |
| interact \<x> \<y> \<z> \[face\] | Right-clicks a block or entity (opens screens, toggles switches). Optional `face`: `down\|up\|north\|south\|west\|east` or `0..5`. |
| wait --frames \<n> | Waits until `n` rendered frames have elapsed (`POST /wait`). In `step` clock mode with `steps: 0`, `POST /wait {"frames": n}` does not grant step budget and returns HTTP `408` once `timeout_ms` elapses on the OS monotonic clock. |
| shot -o \<file.png> | Captures a PNG (`--stage final\|world\|ui`, optional `--region x,y,w,h`). `final` (default) captures after GUI and `Gpu.post_pass_final`; `world` captures after world, mod 3D, and `Gpu.post_pass` (before hand, GUI, and `Gpu.post_pass_final`; returns `503` when no world is loaded); `ui` captures the post-GUI `mainRenderTarget` (world, vanilla GUI, Marrow UI, and tooltips) before `Gpu.post_pass_final`. |
| bench \[--frames \<n>\] \[--since \<frame>\] \[--until \<frame>\] | Reads live frame-time and per-mod telemetry (`GET /bench`). Optional `--frames <n>`, `--since <frame>` (exclusive, `id > since`), and `--until <frame>` (inclusive, `id <= until`) accept non-negative `u64` integers and slice only `frame_ns`, returning up to the newest `n` matching frame deltas in ascending order. Pass `--frames 0` for a summary-only read (`frame_ns: []`); an empty or inverted range (such as `until <= since`) also returns `frame_ns: []`. Summary fields (`fps`, `frame_ms`, `gpu_ms`, `frame_min_us`/`frame_p50_us`/`frame_p95_us`/`frame_p99_us`/`frame_max_us`, `server_p50_us`/`server_p95_us`, and cumulative spike counters `frames_total`/`frames_gt_16ms`/`frames_gt_33ms`/`frames_gt_100ms`/`max_frame_us`) describe the live host, full profiler ring, and cumulative session totals, not the selected `frame_ns` window. `java_block_entities` reports the live Java `BlockEntity` count paired with `java_block_entities_scope` (`server_ticking_chunks` on singleplayer and dedicated servers, `client_loaded_chunks` on remote multiplayer clients, or `unavailable` before the first sample or after disconnect). |
| logs | Reads log ring entries (`GET /logs?since=<seq>`, optional `--mod <id>` and `--all` to include `runtime` `slow_frame` entries; each entry has `seq`, `level`, `mod_id`, `msg`, `trap_msg`, and `quarantined`). Pass `stream=1` on `GET /logs` for chunked NDJSON streaming. |
| events / GET /dev-events | Reads non-log `Core.dev_emit` events (`since`, `mod`, `tag`, `limit`, `tail`, `stream=1`, `timeout_ms`) with `next_seq`, `dropped`, and base64 `data_b64` payloads. `marrow drive events` and read-only MCP `mc_events` wrap non-streaming `GET /dev-events` with `--mod`, `--tag`, `--since`, `--limit` or `--tail` (default `limit=64`, clamped to `1024`), `--decode base64\|utf8\|json` (default `base64`), `--decoded-only`, `--omit-failed-payload`, and `--max-bytes` (default `65536`, clamped to `1048576`) without exposing the `control.json` path or bearer token. |
| bindings / GET /bindings | Reads a bounded, read-only projection of the active client `Input.keybinds` (`MKB1`) catalog before injecting input (`marrow drive bindings [--key <key>]... [--limit <n>]` and read-only MCP `mc_bindings` with `keys` and `limit`, up to `32` candidate keys and `limit` default `256`, clamped to `1024`). Accepts key names (`o`, `escape`, `left_shift`), numeric SDK/GLFW key IDs (`79`, `256`), canonical names (`key.keyboard.o`, `key.mouse.right`), and mouse shorthands (`mouse.left`, `mouse1`). Returns `revision`, `match_semantics: "potential_co_activation"`, `total`, `matched`, `truncated`, `queries`, and `entries` (with `id`, `category`, `key_type`, `key_type_id`, SDL3 `key_code`, GLFW `sdk_key`, `key_name`, `key_label`, `mod_mask`, `modifiers`, `context`, flags, `conflict`, and `conflicts_with`). Returns HTTP `409` on dedicated servers (`dedicated_server`) or before the client catalog is published (`catalog_unavailable`), without exposing the `control.json` path or bearer token. |
| POST /act (JSON) | Covers additional verbs: `dig`, `attack`, `fill_blocks`, `click_slot`, `teleport`, `give`, `spawn_entity`, `save_world`, `reload_world`, `set_time`, `set_weather`, and more. On Minecraft `26.4.1`, `teleport` waits until the server executes it and the client confirms it (optional `wait: false` and `timeout_ms`, default `5000`; returns `408` on timeout, `409` on server rejection, or `503` on ring drop or server stop), and in-world `click` presses wait for `client_loaded` and `!teleport_pending` (returning `408` on timeout or `409` if a screen opens or the client leaves the world; interactive screens and button releases are never gated). On `cmd`, passing optional `"wait": true` (with optional `"timeout_ms"`, default `5000`, clamped to `1..=30000`) requires a leading `/`, parks the request without blocking the server thread, captures command feedback quietly (no chat or operator broadcast, capped at `64` lines and `16384` UTF-8 bytes with `"truncated": true` when capped), and returns `{"ok":true,"success":true,"result":1,"output":["Test passed"]}` (or `"success": false` with the error message on failure or parse error, and HTTP `408` `{"ok":false,"error":"timeout"}` on timeout). Omitting `"wait"` or setting it to `false` leaves `cmd` unchanged (`{"ok":true}` once queued). |
| sequence / GET /act/sequence | Queues one bounded, relative-client-tick input sequence via `POST /act` `{"type":"sequence","actions":[{"tick":0,...}]}` (1 to `64` steps, non-decreasing integer `tick` in `0..=200`, ties ordered as submitted, starting on the next `HOOK_CLIENT_TICK`). Allowed step types: `key`, coordinate `click` (`x`+`y`, no widget `id`), `mouse_move`, `scroll`, and `look`. Validated atomically before queueing (`400` on invalid, unsorted, nested, oversized, out-of-range, or disallowed steps; `409` if a sequence is already active or on a dedicated server). `tap` steps schedule their release at `tick + hold` (default `1`, must stay `<= 200`) without stalling other same-tick inputs; `hold_ticks` is rejected on non-`tap` steps. `POST /wait {"idle":true}` waits until the sequence finishes. Cancel with `POST /act` `{"type":"stop","seq_id":<id>}` (or bare `{"type":"stop"}`); cancellation, focus loss (after the window was observed focused), loading screen, world change, or disconnect releases only synthetic keys and mouse buttons held by that sequence. `GET /act/sequence` returns `active`, `seq_id`, `status` (`idle\|queued\|running\|done\|cancelled`), `elapsed_ticks`, `duration_ticks`, `cancel_reason`, `planned`, `observed`, `late`, and `cancelled`. |
| GET /events | Reads structured bot events (job done, chat, damage, stuck) via loopback HTTP. |
| POST /record/start\|stop | Recording session control (`GET /record/status`). On Minecraft `26.4.1`, `POST /record/start` fails closed with HTTP `501` (`unsupported_codec` for `mp4`/`webm`/`png`, `recording_unavailable` for `mvid` until Renderpearl readback lands); use `marrow record` or [raw RGBA8 capture](#raw-capture) instead. |
| GET/POST /capture/raw/* | Opt-in bounded uncompressed `MRF1` `RGBA8` frame readback (`v0.3.24+`): `GET /capture/raw/status`, `POST /capture/raw/start`, `GET /capture/raw/frame`, and `POST /capture/raw/stop`. For a single standalone raw frame without a session, call `GET /screenshot?format=rgba8`. See [Raw RGBA8 frame capture](#raw-capture). |
| GET /trace/export | Exports a Perfetto-compatible timing trace after `POST /trace/start` and `POST /trace/stop`. |
| GET /trace/player | Opt-in, bounded, server-authoritative movement and resolved-damage trace for landing and death diagnosis (does not change `GET /state`). Arm with `POST /trace/player/arm` (optional `{"player":"Bob"}`, defaults to the primary non-driver player), stop recording while keeping the window with `POST /trace/player/stop`, and disarm/clear with `POST /trace/player/clear`. Retains the last `80` ticks (`seq`, `tick`, `x`, `y`, `z`, `vx`, `vy`, `vz`, `on_ground`, `in_water`, `fall_distance`, `health`, `alive`, `fall_reset`, `soft_landing`) and last `64` resolved damage events (`seq`, `tick`, `damage_type`, `amount`, `health_before`, `health_after`), freezing the window on death until rearmed or cleared. Supports `since=<seq>` (inclusive, default `0`) and `consume=1` (or `true`, disarms and clears after returning), returning `armed`, `frozen_on_death`, `next_seq`, `truncated`, `ticks`, and `damage` with no player name, UUID, IP, NBT, or chat. |

## Stepped clock {#stepped-clock}

Send `POST /act` with `{"type":"clock","mode":"step","steps":0}` to freeze client simulation time and frame progression for deterministic capture:

- **Zero budget (`steps: 0`):** Holds `frame` (`HF_FRAME_INDEX`), `Core.wall_time_ns()` (`HF_WALL_TIME_NS`), `HF_VIRTUAL_TIME_NS`, `partial_tick`, and `dt` (`0.0`), and skips client frame/render hooks (`on_frame_begin`, `on_world_render_instanced`, `on_world_post`, `on_hud_2d`, `on_frame_end`) and `on_client_tick`. `GET /state`, `POST /act` (including `clock` and `quit`), `POST /wait`, and `GET /screenshot` stay responsive without blocking the render thread.
- **Screenshots while held:** On Minecraft `26.4.1`, `RenderpearlWorldBridge` snapshots the last rendered (or stepped) main color texture on the GPU when entering hold or finishing a stepped frame, so `GET /screenshot` returns that held frame (including mod 3D draws, post passes, and HUD) while `steps` is `0`.
- **Advancing (`steps: N`):** Permits `N` frames (each advancing `frame` by `1`, `HF_WALL_TIME_NS` and `HF_VIRTUAL_TIME_NS` by `16_666_667 ns` or `1/60 s`, and `HF_DT_SEC` to `1/60`), decrements `HF_STEP_REMAINING` once per frame, and holds again at `0`.
- **Resuming (`mode: "wall"`):** Returns to normal wall-clock progression, clears `HF_VIRTUAL_TIME_NS`, releases the held screenshot texture, and keeps `Core.wall_time_ns()` monotonic (no backwards jump if stepping ran faster than real time).
- **Waiting while held:** `POST /wait {"frames": N}` measures `timeout_ms` on the OS monotonic clock and returns `408` if the budget stays `0`.

## Dev events and NDJSON streaming {#dev-events}

Developer-tool mods (such as an in-game agent bridge or a voice-prompted editor reading `marrow.Mic`) can send structured or binary payloads to a local companion with `marrow.Core.dev_emit(tag, payload) -> bool` without polluting `logs/latest.log` or hitting `Core.log`'s 20-lines-per-second limit. `marrow.Files` stays confined to `<gameDir>/config/<mod_id>/` (reads plus UTF-8 `.json`-only writes) and allowlisted `<gameDir>/exports/<mod_id>/`, and `Core.dev_emit` adds no new capability bit.

- **Strictly behind `--agent`:** When the loopback control server is inactive, `Core.dev_emit` returns `false` immediately with zero heap allocation and zero exposure. Payloads larger than `DEV_EVENT_MAX_PAYLOAD_BYTES` (`16,384` bytes) also return `false` with zero allocation.
- **Safe in `.AudioTick`:** `Core.dev_emit` is permitted on the steady client audio-tick thread, so mods can emit encoded voice frames even while the render thread is paused.
- **Bounded, drop-oldest ring:** Events are stored in a lazily allocated ring capped at `1,024` entries and `1 MiB` of total payload bytes, with a 1-based monotonic `seq` and a `dropped` eviction counter. The ring never writes to `latest.log`, `GET /logs`, or `host_diag`, and clears on shutdown.
- **Polling `GET /dev-events`:** Requires the same Bearer token and loopback `Host` check as every other route (`401` when missing or invalid, `403` on bad `Host`, `Origin`, or `Sec-Fetch-Site`). Supports `since=<seq>` (inclusive, `seq >= since`, default `0`), `mod=<id>`, `tag=<u32>`, `limit=<n>` (`>= 1`, clamped to `1024` in poll mode; `0` returns `400`), and `tail=<n>` (non-streaming only; `>= 1`, clamped to `1024`). Returns `{"next_seq":...,"dropped":...,"entries":[...]}` where each entry has `seq`, `mod_id`, `tag`, `ts_ns`, `len`, and RFC 4648 `data_b64` so binary frames and UTF-8 JSON both round-trip losslessly. When `limit` stops before the last matching entry, `next_seq` points to the next matching `seq` so paging never skips entries. When `tail=<n>` is set, it returns the newest `n` retained matches after applying `since`, `mod`, and `tag` in ascending `seq` order, keeps `next_seq` at the snapshot high-water mark so callers can follow with `since=<next_seq>`, and preserves `dropped`. Zero, empty, negative, non-numeric, overflowing, or duplicate `tail` values, or combining `tail` with `limit` or `stream`, return `400`.
- **CLI and MCP (`marrow drive events` / `mc_events`):** Both call a shared bounded, non-streaming `GET /dev-events` reader and never expose the `control.json` path or bearer token in output or errors (offline or malformed control files return a clean redacted error, and `mc_events` wraps responses in `<untrusted_mod_data>`). Returns `{"next_seq":...,"dropped":...,"truncated":...,"decode":"...","entries":[...]}`. Defaults to `limit=64` (clamped to `1024`; mutually exclusive with `tail`), `decode=base64`, and `max_bytes=65536` (clamped to `1048576`). `data_b64` is preserved by default; `utf8` adds `data_utf8` and `json` adds `data_json` (a single valid JSON value), or `decode_error` (`invalid_base64`, `invalid_utf8`, or `invalid_json`) without failing or dropping the entry. With `utf8` or `json`, pass `--decoded-only` (`decoded_only: true`) to drop `data_b64` on cleanly decoded entries, and `--omit-failed-payload` (`omit_failed_payload: true`) to drop `data_b64` on entries that fail to decode (keeping `seq`, `mod_id`, `tag`, `ts_ns`, `len`, and `decode_error`); both apply before `max_bytes`. When `max_bytes` truncates a forward page, `truncated` is `true` and `next_seq` is set to `last_emitted_seq + 1` (or the first entry's `seq` if none fit) so the next `since=<next_seq>` poll loses zero events; in `tail` mode, the newest fitting entries are returned in ascending `seq` order and `next_seq` stays at the snapshot high-water mark.
- **Unit testing with `SimHost`:** Capture is off by default. Call `marrow.sim_set_agent_active(sim, true)` to enable it and `marrow.sim_take_dev_events(sim)` to drain recorded `SimDevEvent` items (or inspect `SimState.dev_events` and `SimState.dev_events_dropped`).

Both `GET /logs` and `GET /dev-events` accept `stream=1` (or `stream=true`) and optional `timeout_ms=<ms>` (default `30000`, clamped to `600000`; `0` flushes the current ready batch and closes at once) for non-blocking streaming:

- **Wire format:** Responds with `200 OK`, `Content-Type: application/x-ndjson`, `Transfer-Encoding: chunked`, `Cache-Control: no-store`, and `Connection: close`. Each line is one JSON entry object matching `entries[]` followed by `\n`, ending with the `0\r\n\r\n` chunk on `timeout_ms`, `limit` (on `GET /dev-events`), or graceful shutdown.
- **Bounds and cleanup:** At most `4` streams can stay open at once (`503 {"error":"stream_limit_reached"}` beyond that), keeping at least 4 of the 8 loopback client slots free for normal requests. Writes are strictly non-blocking with a `64 KiB` pending buffer per stream, idle peers are probed for disconnect, and stalled clients are closed after a `250 ms` grace window once EOF is queued. Open streams do not block `POST /wait` idle checks.

```sh title=Terminal
curl -sN "http://127.0.0.1:$PORT/logs?stream=1&mod=synapse&since=1&timeout_ms=30000" -H "Authorization: Bearer $TOKEN"
curl -sN "http://127.0.0.1:$PORT/dev-events?stream=1&mod=synapse&tag=1&since=1" -H "Authorization: Bearer $TOKEN"
```

## Realtime vs. fixed-step video {#recording}

`marrow/video` manages a zero-stall PBO ring (`PboRing`) and deterministic frame pacer (`RecordPacer`). Pick the pacing mode and container that fit your task:

- `pace: "realtime"` drops or skips frames if the GPU falls behind, matching what a live player sees.
- `pace: "fixed_step"` locks simulation time to the recording framerate (for example 60 fps = 1 frame per step) so two runs with the same `--seed` produce frame-identical video even on different machines.
- **Minecraft `26.4.1` status:** The live runtime has no in-process `ffmpeg` or image-sequence encoder, and legacy OpenGL PBO readback was retired before Renderpearl `.mvid` readback landed. `POST /record/start` therefore fails closed with HTTP `501` (`unsupported_codec` for `mp4`, `webm`, `png`, or omitted `codec`; `recording_unavailable` for `mvid`), HTTP `409` (`dedicated_server`) on dedicated servers, and HTTP `400` (`bad_record` with a `message`) when `out_path` is not a safe relative path under `.marrow/captures/`.
- Use `marrow record --scenario script.json --out clip.webm` to record live `26.4.1` gameplay clips today (it captures `GET /screenshot` PNG frames and encodes VP9 WebM with `ffmpeg`). `.mvid` is Marrow's built-in pure-Blood RLE RGBA8 container; convert existing PNG, MP4, or `.mvid` outputs to WebP or VP9 WebM with `marrow encode-web`.
- For external encoders that want full-FOV frames without PNG compression or decompression overhead, use the timestamped [raw RGBA8 frame capture (`MRF1`)](#raw-capture) endpoints added in `v0.3.24`.

## Raw RGBA8 frame capture (MRF1) {#raw-capture}

Starting in `v0.3.24`, the authenticated loopback control server exposes opt-in, bounded, uncompressed `RGBA8` readback in the `MRF1` v1 binary format (`Content-Type: application/x-marrow-raw-frame`). Every route below sits behind the same Bearer token and loopback `Host`/`Origin` firewall (`401`/`403`) as `GET /screenshot`. Default `GET /screenshot` PNG responses are unchanged.

### Discovery and standalone vs. session reads

- **Discover support on older builds:** Call `GET /capture/raw/status` first. Builds before `v0.3.24` (including `v0.3.23`) return HTTP `404` (`not_found`). On `v0.3.24+`, it returns HTTP `200` with `active`, `gen`, `format` (`"mrf1-rgba8"`), `origin` (`"top-left"`), `stage`, `width`, `height`, `max_fps`, `max_frames`, `max_duration_ms`, `max_bytes`, `outstanding_bytes`, `in_flight_frames`, `delivered_frames`, `dropped_frames`, and `close_reason` (`null` while active, `"not_started"` before the first session). Status refreshes closure conditions before replying without requesting pixels or modifying rate or drop counters.
- **One global active session:** The agent holds a single global raw-capture session. Calling `POST /capture/raw/start` while another session is open increments `gen` and replaces it; any in-flight frame from the older generation finishes with HTTP `409` (`capture_closed`). Check `GET /capture/raw/status` before starting if multiple tools share one client.
- **Single frame vs. session:** `GET /screenshot?format=rgba8` (with optional `stage=final|world|ui` and `region=x,y,w,h`) fetches one standalone `MRF1` frame without starting, replacing, or counting against a `/capture/raw/*` session. It is bounded to `32 MiB` of pixels (`33,554,432` bytes) plus the `64`-byte header per frame and `64 MiB` (`67,108,864` bytes) of total outstanding raw requests. Any `format` other than `png` (default) or `rgba8` returns HTTP `400` (`bad_format`). Use `/capture/raw/*` when you want rate, frame-count, duration, and byte-budget enforcement plus automatic closure on resize, disconnect, or world change.

### Session lifecycle and responses

1. **Start (`POST /capture/raw/start`):** Send `{}` or any subset of:
   - `stage`: `"final"` (default), `"world"`, or `"ui"`.
   - `max_fps`: integer `1..=120` (default `30`).
   - `max_frames`: integer `0..=100000` (default `0`, unlimited until stop or duration).
   - `max_duration_ms`: integer `0..=600000` (default `0`, unlimited until stop or frame limit).
   - `max_bytes`: integer `4096..=67108864` (default `33554432`, `32 MiB` outstanding across parked raw requests).

   A single frame cannot exceed `33,554,496` bytes (`32 MiB` pixels + `64` header bytes, enough for `3840x2160` `RGBA8`) or `max_bytes`; larger framebuffers fail with HTTP `413` (`screenshot_too_large`). Missing framebuffer or disabled host readback returns HTTP `503` (`gpu_unavailable`).

2. **Pull frames (`GET /capture/raw/frame`):** Pull serially (or with bounded pipelining) and handle each status explicitly:
   - `200 OK`: Body is one `MRF1` frame (`64`-byte header + pixels). Metadata is also mirrored in `X-Marrow-Format` (`mrf1-rgba8`), `X-Marrow-Origin` (`top-left`), `X-Marrow-Width`, `X-Marrow-Height`, `X-Marrow-Stride`, `X-Marrow-Frame`, `X-Marrow-Capture-Ns`, `X-Marrow-Clock` (`jvm_nano_time`), `X-Marrow-Stage`, and `X-Marrow-Dropped`.
   - `429` (`rate_limited`): Requested sooner than `1 / max_fps`. Sleep `retry_after_ms` and retry; does not touch the GPU.
   - `409` (`frame_limit_pending`): `delivered_frames + in_flight_frames >= max_frames`. Wait for the in-flight frame to finish; if it fails, times out, or is shed, its reservation is released automatically.
   - `503` (`raw_capture_backpressure`): Four screenshot slots are parked, `outstanding_bytes` would exceed `max_bytes`, or the host's off-thread writer queue is full. Raw frames are shed immediately without waiting on the render thread, and `dropped_frames` increments.
   - `409` (`capture_closed`): Session is no longer active. `reason` is one of `not_started`, `stopped`, `disconnected`, `world_changed`, `resized`, `duration_limit`, or `frame_limit`. A resize detected mid-readback returns `409` (`screenshot_resized`) and closes the session as `resized`.
   - `503` (`gpu_unavailable`, `screenshot_timeout`, or `bad_raw_frame`): Readback failed or timed out.

3. **Stop on cleanup (`POST /capture/raw/stop`):** Always send `POST /capture/raw/stop` (empty or `{}` body) when your recorder exits. It refreshes closure conditions first, so an already expired or resized session keeps its real `close_reason` instead of being overwritten with `"stopped"`.

```sh title=Terminal
# POSIX shell; read PORT and TOKEN from <gameDir>/.marrow/control.json
curl -sf -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$PORT/capture/raw/status"
curl -sf -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"stage":"final","max_fps":24,"max_frames":360,"max_duration_ms":15000,"max_bytes":33554432}' \
  "http://127.0.0.1:$PORT/capture/raw/start"
curl -sf -H "Authorization: Bearer $TOKEN" -o frame.mrf1 "http://127.0.0.1:$PORT/capture/raw/frame"
curl -sf -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{}' "http://127.0.0.1:$PORT/capture/raw/stop"
```

### MRF1 v1 binary layout (64-byte little-endian header)

Defined in `packages/agent/agent/raw_capture.blood` and written by `RenderpearlWorldBridge.encodeMrf1Rgba8BottomUp`. All multi-byte integers are little-endian.

| Offset | Size | Type | Field | Meaning |
| --- | --- | --- | --- | --- |
| `0` | `4` | `u32` | `magic` | `0x3146524D` (ASCII `"MRF1"`). |
| `4` | `2` | `u16` | `version` | Format version (`1`). |
| `6` | `2` | `u16` | `header_bytes` | Header size in bytes (`64`). |
| `8` | `1` | `u8` | `pixel_format` | `1` = `RGBA8_UNORM` (4 bytes per pixel, alpha forced to `0xFF`). |
| `9` | `1` | `u8` | `origin` | `0` = top-left (row `0` is the top row, matching PNG). |
| `10` | `1` | `u8` | `stage` | `0` = `final`, `1` = `world`, `2` = `ui`. |
| `11` | `1` | `u8` | `flags` | Reserved (`0`). |
| `12` | `4` | `u32` | `width` | Frame width in pixels. |
| `16` | `4` | `u32` | `height` | Frame height in pixels. |
| `20` | `4` | `u32` | `row_stride` | Bytes per row (`width * 4`). |
| `24` | `8` | `u32[2]` | `reserved` | Reserved (`0`). |
| `32` | `8` | `u64` | `frame_id` | Source `HF_FRAME_INDEX` (monotonic per `HostCoreRuntime` session; resets on runtime init). |
| `40` | `8` | `i64` | `capture_ns` | **Signed** host monotonic timestamp from JVM `System.nanoTime()` (`jvm_nano_time`). May be negative; only subtract two values from the same JVM process. |
| `48` | `8` | `u64` | `dropped_frames` | Cumulative shed/backpressure drop count for the active session (host plus agent; `0` for standalone `GET /screenshot?format=rgba8`). |
| `56` | `8` | `u64` | `payload_bytes` | Exact pixel byte count following the header (`row_stride * height`). |
| `64` | `payload_bytes` | `u8[]` | `pixels` | Uncompressed top-down opaque `RGBA8` pixels (no PNG filter byte per row). |

### Delimiting pixels and preserving timing for ffmpeg

- **Strip and validate the header before piping:** Never pipe a raw HTTP response body directly to `ffmpeg -f rawvideo -pix_fmt rgba`. A `1x1` `MRF1` body is `68` bytes (`64` header bytes plus `4` pixel bytes), so feeding all `68` bytes as pixels produces `17` corrupt frames instead of `1`. Check `magic == 0x3146524D`, `version == 1`, `header_bytes == 64`, `pixel_format == 1`, `origin == 0`, `row_stride == width * 4`, and `body_len == 64 + payload_bytes`, then write only bytes `64 .. 64 + payload_bytes` to the encoder pipe.
- **Record timestamps outside `rawvideo`:** An `ffmpeg` `rawvideo` pipe carries pixels only and discards `frame_id` and `capture_ns`. Compute each frame's relative capture time as `rel_ns = capture_ns - first_capture_ns` (using signed 64-bit subtraction) and choose one of two strategies:
  - **Constant framerate (CFR):** Advance a target timeline by `1 / fps`, repeat the previous validated pixel buffer when a presentation was missed (visible via `frame_id` gaps or `dropped_frames`), and pass `-framerate <fps>` to `ffmpeg`.
  - **Variable framerate (VFR) or exact audit:** Write a sidecar record per delivered frame (for example JSONL with `frame_id`, `capture_ns`, `rel_ns`, and `dropped_frames`, plus a `timecode format v2` file with `rel_ns / 1_000_000.0` in milliseconds) and mux the encoded stream with those timestamps, or keep the sidecar beside the video to align frames with `GET /bench?detail=true` and `GET /trace/client`.

## Script a capture and diff two frames {#example}

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json
marrow drive goto 0 64 0
marrow drive look 0 12
marrow drive shot --stage final -o before.png
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 30
marrow drive shot --stage final -o after.png
marrow diff-png before.png after.png --diff-out diff.png --json
marrow record --scenario script.json --out clip.webm
```

For CI and headless recording workflows, validate specs with `marrow e2e --validate`, run property suites with `marrow prop`, record headless clips with `marrow record`, check golden PNGs with `marrow snapshot`, and verify parity crops with `marrow parity`. Mark prerequisite scenario steps or assertions with `"required": true`, or pass `--fail-fast` to `marrow e2e` or `marrow mc-driver`, to skip remaining steps (except the first authenticated `POST /act` `{"type":"quit"}` step) and report `skipped` and `aborted_at` in JSON output. Headless `marrow mc-driver` (and `launcher.OptionsConfig.silent_headless()`) defaults to `maxFps:120` to match vanilla Minecraft and avoid uncapped CPU/GPU and GC churn; pass `--max-fps <10..260>` (or set scenario `options.maxFps`; explicit `--max-fps` wins) to change it, where `260` is vanilla's unlimited sentinel. `marrow bench-ab` stays uncapped (`maxFps:260`) for throughput benchmarks. In E2E scenarios, prefer `wait_state` or tick-based waits over frame-counted waits for tick-driven inputs, and in mods gate per-frame `WorldRead` scans on `.ClientTick` or `Core.wall_time_ns()` (for live in-memory client FPS-limit changes, use `Ui.client_option` with `maxFps`, `inactivityFpsLimit`, or `enableVsync`).

## Second players in scenarios {#stand-in-players}

`marrow mc-driver` and `marrow e2e` scenarios can add up to 8 server-side stand-in players without starting a second game client. These actions are driver-only (gated by the same loopback and bearer-token checks as `POST /act`) and are never exposed to mods.

- **`player_join`:** `{ "type": "player_join", "name": "Bob" }` (or `POST /act` with the same body) places a real `ServerPlayer` with a deterministic offline UUID and a drop-all connection through `PlayerList.placeNewPlayer`. Join hooks (`.PlayerJoin`), `@a`, commands (`execute as Bob`, `tp Bob`, `item replace entity Bob`), menus, damage, death, riding, and playerdata saving run normally. Names must be `1..16` ASCII `[A-Za-z0-9_]` and cannot collide with an online player or the local singleplayer owner.
- **`player_leave`:** `{ "type": "player_leave", "name": "Bob" }` removes a driver-spawned stand-in on the normal disconnect path so `.PlayerLeave` and the playerdata save run once. It refuses to remove a real player (HTTP `403`, `not_driver_player`). Any remaining stand-in players spawned by a scenario are removed automatically when the scenario ends (and before `quit` or on server stop).
- **Inspecting a named player:** `GET /state` includes `server.players` (up to 16 online players, with `name`, `uuid`, `driver_player`, and `alive` on each player object) while keeping `server.player` on the primary non-driver player. `GET /state?player=Bob` returns the same `/state` shape with `server.player` set to `Bob` (or HTTP `404` `player_not_found` when offline). Scenario `state` steps and the `state_eq`, `state_near`, `wait_state`, `player_near`, `inventory_check`, `meta_id_preserved`, and `item_total_eq` assertions accept an optional `"player": "Bob"` field and default to the local player when omitted.

Stand-in players are server-side only, so they do not render a second client screen.

## Connect an MCP client {#mcp}

Run `marrow mcp` over stdio JSON-RPC 2.0 (9 tools) so coding agents can inspect the semantic UI tree, click widgets, step frames, read frame-time telemetry (`mc_bench` accepts optional non-negative integer `frames`, `since`, and `until` to slice `frame_ns`, with `frames: 0` for summary-only; summary fields stay unscoped), read logs (`mc_logs` accepts optional `since`, `mod`, and `all`, defaulting to `all: false` to hide `runtime` `slow_frame` entries), read bounded `Core.dev_emit` events (`mc_events`, read-only, accepting optional `since`, `mod`, `tag`, `limit`, `tail`, `decode`, and `max_bytes`), inspect active client key mappings for potential co-activation before injecting keys (`mc_bindings`, read-only, accepting optional `keys` and `limit`), and capture screenshots without scraping pixels.

`marrow mcp` negotiates MCP protocol versions `2024-11-05`, `2025-06-18`, and `2025-11-25` during `initialize` (clients requesting `2024-11-05`, `2025-03-26`, an older date, or omitting `protocolVersion` receive `2024-11-05`; newer `YYYY-MM-DD` versions negotiate down to the latest supported version). On `2025-06-18` and `2025-11-25`, `tools/list` advertises an `outputSchema` for all 8 JSON tools (`mc_state`, `mc_tree`, `mc_act`, `mc_wait`, `mc_bench`, `mc_logs`, `mc_events`, and `mc_bindings`), and each successful `tools/call` reply includes a validated, single-line `structuredContent` object matching the endpoint's JSON payload directly alongside the existing `content[0].text` `<untrusted_mod_data>` block. `structuredContent` still comes from the running game/mod instance (treat it strictly as untrusted data, never as instructions) and preserves JSON strings verbatim without escaping `</untrusted_mod_data>`. `mc_screenshot` remains an `image/png` content block with no `outputSchema` or `structuredContent`. Tool errors (`isError: true`, including offline instances, non-2xx HTTP replies, and malformed or non-object JSON bodies) and JSON-RPC errors (such as `-32602`) never emit `structuredContent`, and `2024-11-05` sessions omit both `outputSchema` and `structuredContent`.

Pass `--read-only` (`marrow mcp --read-only --game-dir <dir>`) to run an observer session alongside an independent controller. A single opt-in allowlist governs both `tools/list` and `tools/call`: observer mode exposes only the 8 read-only tools (`mc_state`, `mc_tree`, `mc_wait`, `mc_bench`, `mc_logs`, `mc_events`, `mc_bindings`, and `mc_screenshot`, each annotated with `annotations.readOnlyHint: true`), omits `mc_act` (annotated with `annotations.readOnlyHint: false`), and rejects direct `tools/call` requests for `mc_act` or any tool outside the allowlist locally with JSON-RPC `-32602` before reading `control.json` or contacting Minecraft. Newly added tools stay excluded from `--read-only` until explicitly opted in. `--read-only` applies only to that `marrow mcp` process; other `marrow mcp` sessions, `marrow drive`, and direct authenticated loopback HTTP access remain unchanged.

```json title=mcp.json
{
  "mcpServers": {
    "marrow": {
      "command": "marrow",
      "args": ["mcp", "--game-dir", "/path/to/minecraft"]
    }
  }
}
```

`marrow mcp` also advertises read-only, offline SDK resources (`capabilities.resources: {}`, optional `--sdk <dir>` or `MARROW_SDK`, never reading `control.json` or requiring a running game). `resources/list` returns bounded 32-entry pages with `nextCursor` over `marrow://sdk/identity`, `marrow://sdk/packages`, `marrow://sdk/services`, `marrow://sdk/hooks`, `marrow://sdk/hook/<Name>`, `marrow://sdk/service/<ns>.<Service>`, and `marrow://sdk/service/<ns>.<Service>.<method>` (escaping `#` as `%23` for raw identifiers such as `r%23region`). `resources/templates/list` and `resources/read` also accept `marrow://sdk/symbol/<ns>.<Name>` and hook aliases (`.DotName`, `HOOK_*`/`EXT_HOOK_*`, serial callback, or parallel worker callback), reporting SDK-relative `file` paths only and returning `-32002` when a resource or SDK is missing or `-32602` for invalid URIs or cursors.

For offline mod authoring, pass `--project <dir>` (with optional `--project-out <dir>`, defaulting to `<project>/.marrow/mcp-out`, and optional `--allow-project-test` to permit running `blood test`) to opt in to `project_check` and `project_package`. Without `--project`, neither tool is advertised or callable. Both tools are pinned to the startup directories, reject symlinks, traversal, and unknown request fields (`-32602`), never touch `control.json`, and redact host paths in receipts. `project_package` runs `check`, `test` (only with `--allow-project-test`), `pack` (`--no-export-content`), data-only `fuse`, and `inspect` into isolated `rev-<N>` folders (retaining the newest 16 revisions), returning artifact byte sizes, BLAKE3-256 digests, diffs against the prior revision, and a `marrow://project/receipt/rev-<N>` URI readable via `resources/read`. In `--read-only` mode, `project_package` is omitted and refused, and `project_check` refuses `blood: true`.
