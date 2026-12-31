import { describe, expect, test } from "bun:test";
import {
  isTrustedModArtUrl,
  isTrustedModVideoUrl,
  normalizeRegistryAboutBlocks,
  normalizeRegistryModAbout,
  normalizeRegistryModShots,
  resolveCatalogModMedia,
  sniffModVideo,
} from "../data/catalogSeed";

const gh = (name: string) => `https://raw.githubusercontent.com/alice/demo/v0.0.1/media/${name}`;

describe("mod gallery and inline comparison media helpers", () => {
  test("enforces the exact trusted mod-page image allowlist", () => {
    expect(isTrustedModArtUrl(gh("a.png"))).toBe(true);
    expect(isTrustedModArtUrl(gh("a.webp"))).toBe(true);
    expect(isTrustedModArtUrl(gh("a.jpg"))).toBe(true);
    expect(isTrustedModArtUrl(gh("a.jpeg"))).toBe(true);
    expect(isTrustedModArtUrl("https://marrowmc.com/media/standalone-sunset-vanilla.webp")).toBe(true);

    for (const bad of [
      "https://evil.example/a.png",
      "http://raw.githubusercontent.com/a/b/c.png",
      "https://raw.githubusercontent.com@evil.example/a.png",
      "https://raw.githubusercontent.com/a/../b.png",
      "https://raw.githubusercontent.com/a/b/c.png?x=1",
      "https://raw.githubusercontent.com/a/b/c.svg",
      "https://github.com/a/b/releases/download/v1/c.png",
      "https://marrowmc.com/media/../../x.webp",
      "https://marrowmc.com/media/x.png",
      "",
      null,
    ]) {
      expect(isTrustedModArtUrl(bad)).toBe(false);
    }
  });

  test("normalizes shots, drops duplicate/invalid ids, untrusted before, and bad labels, and caps at 12", () => {
    const shots = normalizeRegistryModShots([
      {
        id: "sunset-1",
        art: gh("a.webp"),
        title: "Sunset",
        same_spot: true,
        before: gh("a-before.png"),
        before_label: "Vanilla",
        after_label: "Demo",
      },
      {
        id: "sunset-1",
        art: "https://marrowmc.com/media/bs-v2-solstice.webp",
        same_spot: true,
        before: "https://evil.example/x.png",
        before_label: "Bad\nLabel",
        after_label: "x".repeat(33),
      },
      { id: "BadId", art: "https://evil.example/drop.png" },
    ]);
    expect(shots).toEqual([
      {
        id: "sunset-1",
        art: gh("a.webp"),
        title: "Sunset",
        same_spot: true,
        before: gh("a-before.png"),
        before_label: "Vanilla",
        after_label: "Demo",
      },
      {
        art: "https://marrowmc.com/media/bs-v2-solstice.webp",
        same_spot: true,
      },
    ]);

    const many = normalizeRegistryModShots(
      Array.from({ length: 20 }, (_, i) => ({ art: gh(`${i}.webp`) }))
    );
    expect(many.length).toBe(12);
  });

  test("resolves per-shot before precedence, mirrored /media/registry/ paths, and skips dangling about_blocks", () => {
    const { gallery, aboutBlocks } = resolveCatalogModMedia(
      "Demo",
      [
        {
          id: "hero",
          art: "/media/registry/demo-shot-0-abcdef012345.webp",
          title: "Hero view",
          same_spot: true,
          before: "/media/registry/demo-shot-0-before-abcdef012345.webp",
          before_label: "Off",
          after_label: "On",
        },
        {
          id: "legacy",
          art: "https://marrowmc.com/media/bs-v2-solstice.webp",
          same_spot: true,
        },
        {
          art: gh("plain.jpg"),
        },
      ],
      "https://marrowmc.com/media/standalone-sunset-vanilla.webp",
      [
        "Short summary.",
        "First paragraph.",
        { shot: "hero" },
        { shot: "missing" },
        { shot: "hero", extra: 1 },
        42,
        { shot: "legacy" },
      ],
      "Short summary."
    );

    expect(gallery).toEqual([
      {
        id: "hero",
        src: "/media/registry/demo-shot-0-abcdef012345.webp",
        alt: "Hero view",
        caption: "Hero view",
        beforeSrc: "/media/registry/demo-shot-0-before-abcdef012345.webp",
        beforeLabel: "Off",
        afterLabel: "On",
      },
      {
        id: "legacy",
        src: "/media/bs-v2-solstice.webp",
        alt: "Demo screenshot 2",
        beforeSrc: "/media/standalone-sunset-vanilla.webp",
      },
      {
        src: gh("plain.jpg"),
        alt: "Demo screenshot 3",
      },
    ]);
    expect(aboutBlocks).toEqual([
      { kind: "text", text: "First paragraph." },
      { kind: "shot", shotId: "hero" },
      { kind: "shot", shotId: "legacy" },
    ]);

    expect(normalizeRegistryModAbout(["Short summary.", "Body.", "Bad\u202etext"], "Short summary.")).toEqual([
      "Body.",
    ]);
    expect(normalizeRegistryAboutBlocks([{ shot: "hero" }, { shot: "nope" }], new Set(["hero"]))).toEqual([
      { shot: "hero" },
    ]);
  });

  test("enforces trusted video URL allowlist, container sniffing, 4-clip cap, and same-origin display", () => {
    expect(isTrustedModVideoUrl(gh("clip.webm"))).toBe(true);
    expect(isTrustedModVideoUrl("https://raw.githubusercontent.com/alice/demo/abcdef01/media/clip.mp4")).toBe(true);
    expect(isTrustedModVideoUrl("https://raw.githubusercontent.com/alice/demo/refs/tags/v0.0.1/media/clip.webm")).toBe(true);
    expect(isTrustedModVideoUrl("https://marrowmc.com/media/laserio-beams-loop.webm")).toBe(true);
    expect(isTrustedModVideoUrl("https://marrowmc.com/media/laserio-beams-loop.mp4")).toBe(true);
    for (const bad of [
      "https://evil.example/a.webm",
      "http://raw.githubusercontent.com/a/b/v1/c.webm",
      "https://raw.githubusercontent.com/a/b/v1/../c.webm",
      "https://raw.githubusercontent.com/a/b/v1/%2e%2e/c.webm",
      "https://raw.githubusercontent.com/a/b/main/c.webm",
      "https://raw.githubusercontent.com/a/b/refs/heads/main/c.webm",
      "https://raw.githubusercontent.com/a/b/v1/c.webm?x=1",
      "https://raw.githubusercontent.com/a/b/v1/c.gif",
      "https://github.com/a/b/releases/download/v1/c.webm",
      "https://marrowmc.com/media/sub/x.webm",
      null,
    ]) {
      expect(isTrustedModVideoUrl(bad)).toBe(false);
    }

    const webm = new Uint8Array([0x1a, 0x45, 0xdf, 0xa3, 0x93, 0x42, 0x82, 0x84, 0x77, 0x65, 0x62, 0x6d]);
    const mkv = new Uint8Array([0x1a, 0x45, 0xdf, 0xa3, 0x93, 0x42, 0x82, 0x88, ...Buffer.from("matroska", "ascii")]);
    const mp4 = new Uint8Array(16);
    mp4[3] = 16;
    mp4.set(Buffer.from("ftypmp42", "ascii"), 4);
    const mov = new Uint8Array(16);
    mov[3] = 16;
    mov.set(Buffer.from("ftypqt  ", "ascii"), 4);
    expect(sniffModVideo(webm)).toBe("webm");
    expect(sniffModVideo(mkv)).toBeNull();
    expect(sniffModVideo(mp4)).toBe("mp4");
    expect(sniffModVideo(mov)).toBeNull();

    // normalizeRegistryModShots drops video on comparison shots, untrusted URLs, and past MAX_MOD_VIDEO_SHOTS (4).
    const norm = normalizeRegistryModShots([
      { art: gh("0.webp"), video: gh("0.webm"), before: gh("0b.webp") },
      { art: gh("1.webp"), video: gh("1.webm"), same_spot: true },
      { art: gh("2.webp"), video: "https://evil.example/x.webm" },
      ...Array.from({ length: 5 }, (_, i) => ({ art: gh(`v${i}.webp`), video: gh(`v${i}.webm`) })),
    ]);
    expect(norm[0].video).toBeUndefined();
    expect(norm[1].video).toBeUndefined();
    expect(norm[2].video).toBeUndefined();
    expect(norm.filter((s) => s.video !== undefined).length).toBe(4);
    expect(norm[7].video).toBeUndefined();

    // resolveCatalogModMedia emits only same-origin mirrored or marrowmc.com/media videos.
    const { gallery } = resolveCatalogModMedia(
      "Demo",
      [
        { id: "w", art: "/media/registry/demo-shot-0-abcdef012345.webp", video: "/media/registry/demo-shot-0-abcdef012345.webm" },
        { id: "m", art: "/media/registry/demo-shot-1-abcdef012345.webp", video: "/media/registry/demo-shot-1-abcdef012345.mp4" },
        { id: "fp", art: "https://marrowmc.com/media/bs-v2-solstice.webp", video: "https://marrowmc.com/media/demo-loop.webm" },
        { id: "ext", art: gh("ext.webp"), video: gh("ext.webm") },
        { id: "cmp", art: "/media/registry/demo-shot-4-abcdef012345.webp", same_spot: true, video: "/media/registry/demo-shot-4-abcdef012345.webm" },
      ],
      "https://marrowmc.com/media/standalone-sunset-vanilla.webp",
      []
    );
    expect(gallery[0].videoWebm).toBe("/media/registry/demo-shot-0-abcdef012345.webm");
    expect(gallery[0].videoMp4).toBeUndefined();
    expect(gallery[1].videoMp4).toBe("/media/registry/demo-shot-1-abcdef012345.mp4");
    expect(gallery[1].videoWebm).toBeUndefined();
    expect(gallery[2].videoWebm).toBe("/media/demo-loop.webm");
    expect(gallery[3].videoWebm).toBeUndefined();
    expect(gallery[4].videoWebm).toBeUndefined();
    expect(gallery[4].beforeSrc).toBe("/media/standalone-sunset-vanilla.webp");
  });
});