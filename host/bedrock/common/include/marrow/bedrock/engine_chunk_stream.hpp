#ifndef MARROW_BEDROCK_ENGINE_CHUNK_STREAM_HPP
#define MARROW_BEDROCK_ENGINE_CHUNK_STREAM_HPP

/* Reads the chunks a Bedrock client holds straight from the engine's section storage and passes them on
 * whole, with the engine's own light, and only when something in them changed.
 *
 * Layout of 26.71 (the same offsets BlockSource::getBlock uses):
 *   LevelChunk  +0x228 / +0x230  begin / end of the SubChunk array, lowest section first
 *   SubChunk    0x68 bytes: +0x08 sky light, +0x10 block light (2048 bytes each, or null), +0x1c sky light is 15
 *               everywhere, +0x30 blocks
 *   blocks      vtable slot 7 = bits per block (0 = one block everywhere, at +0x08), else +0x08 u32 words with
 *               whole entries per word, then the palette of Block pointers
 * Entries and light nibbles are ordered x, z, y with y fastest. */

#include <array>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace marrow::bedrock {

/* One section ready for the chunk ingest ring: states and light in y, z, x order with x fastest. */
struct ClientSection {
    int32_t         dim = 0;
    int32_t         sx = 0;
    int32_t         sy = 0;
    int32_t         sz = 0;
    const uint32_t *states_yzx = nullptr;   /* 4096 dense states */
    const uint8_t  *sky_light = nullptr;    /* 2048 bytes; null = `sky_fill` everywhere */
    const uint8_t  *block_light = nullptr;  /* 2048 bytes; null = `block_fill` everywhere */
    uint8_t         sky_fill = 0;
    uint8_t         block_fill = 0;
    bool            light_only = false;     /* the blocks are the same as last time */
    bool            replace = false;        /* too much changed for single block changes: treat as loaded anew */
};

/* What one engine section holds. Pointers stay valid only as long as the engine keeps the section. */
struct EngineSectionView {
    uint32_t       bits = 0;          /* per block; 0 = `palette[0]` everywhere */
    const uint8_t *words = nullptr;
    size_t         word_bytes = 0;
    const void *const *palette = nullptr;
    size_t         palette_cap = 0;
    const uint8_t *sky = nullptr;
    const uint8_t *block = nullptr;
    uint8_t        sky_fill = 0;
};

/* Section count of a LevelChunk, or 0 when it does not look like one. */
size_t engine_chunk_section_count(const void *level_chunk) noexcept;
bool   read_engine_section(const void *level_chunk, size_t index, EngineSectionView &out) noexcept;
/* Block pointer at (x, y, z) within the section. */
const void *engine_section_block(const EngineSectionView &v, uint32_t x, uint32_t y, uint32_t z) noexcept;

class ClientChunkStream {
public:
    struct Engine {
        /* The loaded LevelChunk at a chunk position, or null. */
        std::function<const void *(int32_t cx, int32_t cz)> chunk;
        /* Dense state of an engine block. */
        std::function<uint32_t(const void *block)>          dense;
        int32_t                                             min_y = -64;
    };
    struct Sink {
        /* False = no room right now; the section is offered again later. */
        std::function<bool(const ClientSection &)>                                       section;
        std::function<void(int32_t dim, int32_t cx, int32_t cz)>                         unload;
        std::function<void(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t state)> block_changed;
    };
    struct Stats {
        uint64_t columns_sent = 0;
        uint64_t sections_sent = 0;
        uint64_t blocks_changed = 0;
        uint64_t last_us = 0;   /* the last `pump` */
        uint64_t worst_us = 0;
        size_t   loaded = 0;
    };

    /* Another world: nothing sent so far counts any more. */
    void reset();

    /* Sends new chunks around (px, pz), nearest first, for about `budget_us`; follows changes in the ones already
     * sent; lets go of those that are too far away, unloaded or in another dimension. */
    void pump(int32_t dim, double px, double pz, const Engine &engine, const Sink &sink, uint32_t budget_us = 2000u);

    const Stats &stats() const noexcept { return stats_; }

    static constexpr int32_t kRadius = 10;      /* chunks */
    static constexpr int32_t kNearRadius = 4;   /* single block changes are reported up to here */

private:
    static constexpr size_t kMaxSections = 32u;
    using States = std::array<uint32_t, 4096>;

    struct Column {
        int32_t cx = 0;
        int32_t cz = 0;
        std::array<uint64_t, kMaxSections> blocks{};  /* fingerprints of what was sent, 0 = nothing yet */
        std::array<uint64_t, kMaxSections> light{};
        std::array<std::unique_ptr<States>, kMaxSections> states; /* near ones only */
    };

    static uint64_t key(int32_t cx, int32_t cz) noexcept {
        return (static_cast<uint64_t>(static_cast<uint32_t>(cx)) << 32u) | static_cast<uint32_t>(cz);
    }
    /* Sends what differs from last time. False when the sink had no room. */
    bool sync_column(int32_t dim, Column &col, const void *chunk, bool close_by, const Engine &engine, const Sink &sink);

    std::unordered_map<uint64_t, Column> columns_;
    std::vector<std::pair<int32_t, int32_t>> order_;  /* offsets, nearest first */
    int32_t dim_ = 0;
    size_t  next_check_ = 0;
    uint64_t pumps_ = 0;
    Stats   stats_{};
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_ENGINE_CHUNK_STREAM_HPP */
