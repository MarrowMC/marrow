import { useEffect, useRef, useState } from "react";
import { DETAIL_MEDIA_SIZES, mediaSrcSet, mediaThumb } from "../data/catalogData";

type PrerenderDocument = Document & { prerendering?: boolean };

/**
 * Renders a responsive high-priority poster image immediately for fast LCP,
 * then streams the looping video only after load (and after prerender activation).
 */
export function DetailStageVideo({
  poster,
  alt,
  videoWebm,
  videoMp4,
  priority = true,
  eager = true,
}: {
  poster: string;
  alt: string;
  videoWebm?: string;
  videoMp4?: string;
  priority?: boolean;
  eager?: boolean;
}) {
  const posterRef = useRef<HTMLImageElement | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const [ready, setReady] = useState(false);
  const [hasFrame, setHasFrame] = useState(false);

  useEffect(() => {
    if (typeof window === "undefined") return;
    const rm =
      typeof window.matchMedia === "function" &&
      window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    const conn = (navigator as Navigator & { connection?: { saveData?: boolean } }).connection;
    if (rm || conn?.saveData) return;

    const doc = document as PrerenderDocument;
    let raf = 0;
    let observer: IntersectionObserver | null = null;
    const activate = () => {
      if (doc.prerendering) {
        doc.addEventListener("prerenderingchange", activate, { once: true });
        return;
      }
      raf = window.requestAnimationFrame(() => setReady(true));
    };
    const schedule = () => {
      if (eager || typeof IntersectionObserver === "undefined" || !posterRef.current) {
        activate();
        return;
      }
      observer = new IntersectionObserver(
        (entries) => {
          if (entries[0]?.isIntersecting) {
            observer?.disconnect();
            observer = null;
            activate();
          }
        },
        { rootMargin: "200px 0px" }
      );
      observer.observe(posterRef.current);
    };

    if (doc.readyState === "complete") {
      schedule();
    } else {
      window.addEventListener("load", schedule, { once: true });
    }
    return () => {
      window.removeEventListener("load", schedule);
      doc.removeEventListener("prerenderingchange", activate);
      observer?.disconnect();
      if (raf) window.cancelAnimationFrame(raf);
    };
  }, [eager]);

  useEffect(() => {
    if (!ready) return;
    const v = videoRef.current;
    if (!v) return;
    const p = v.play();
    if (p && typeof p.catch === "function") p.catch(() => {});
  }, [ready]);

  return (
    <>
      <img
        ref={posterRef}
        src={mediaThumb(poster)}
        srcSet={mediaSrcSet(poster)}
        sizes={DETAIL_MEDIA_SIZES}
        alt={alt}
        width={1280}
        height={720}
        loading={eager ? "eager" : "lazy"}
        fetchPriority={priority ? "high" : "auto"}
        decoding={eager ? "sync" : "async"}
        style={{
          position: "absolute",
          inset: 0,
          opacity: hasFrame ? 0 : 1,
          transition: "opacity 180ms ease",
          pointerEvents: "none",
        }}
      />
      {ready && (
        <video
          ref={videoRef}
          autoPlay
          loop
          muted
          playsInline
          preload="auto"
          aria-label={alt}
          onLoadedData={() => setHasFrame(true)}
          onPlaying={() => setHasFrame(true)}
        >
          {videoWebm && <source src={videoWebm} type="video/webm" />}
          {videoMp4 && <source src={videoMp4} type="video/mp4" />}
        </video>
      )}
    </>
  );
}