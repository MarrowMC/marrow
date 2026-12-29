import { describe, expect, test } from "bun:test";
import {
  isTrustedModArtUrl,
  normalizeRegistryAboutBlocks,
  normalizeRegistryModAbout,
  normalizeRegistryModShots,
  resolveCatalogModMedia,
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
});