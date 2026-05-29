import { useState, useEffect, useRef, useCallback, memo, RefObject, type PointerEvent as ReactPointerEvent } from "react";
import {
  ChevronLeft,
  MoreHorizontal,
  SkipBack,
  SkipForward,
  Play,
  Pause,
  Shuffle,
  Repeat,
  SlidersHorizontal,
  ListMusic,
  Info,
  X,
  Volume1,
  Volume2,
  Settings,
  AlignLeft,
} from "lucide-react";
import { Song } from "../types";
import { motion, AnimatePresence } from "motion/react";
import { registerPlugin } from '@capacitor/core';
import { Capacitor } from '@capacitor/core';
import { fetchLyrics, LyricsLine } from '../services/lyricsService';

const AndroidAudioEngine = registerPlugin<any>('AndroidAudioEngine');

// Track length in seconds (kept here so the rAF loop, scrubber, and time
// readout share one source of truth).
// Track duration is now dynamic.

// -------------------------------------------------------------------------
// WaveformBars — Stable, memoized waveform.
//
// Two stacked, identical bar layers. The bottom layer is the dim base, the
// top layer is the active colour and is hidden by an inset clip-path that
// the parent PlayerScreen mutates directly (no React re-render per frame).
//
// The bars themselves never change between renders, so React.memo + a
// constant prop set guarantee zero reconciliation while the song plays.
// -------------------------------------------------------------------------
const WAVE_HEIGHTS = [1, 2, 5, 3, 4, 6, 3, 2, 5, 3, 2, 4, 2, 1, 4, 2, 5, 3, 2, 4];

interface WaveformBarsProps {
  isPlaying: boolean;
  progressFillRef: RefObject<HTMLDivElement | null>;
  onSeek:  (value: number) => void;
  onScrub: (value: number) => void;
  triggerVibration: (pattern?: number | number[]) => void;
}

const WaveformBars = memo(function WaveformBars({
  isPlaying,
  progressFillRef,
  onSeek,
  onScrub,
  triggerVibration,
}: WaveformBarsProps) {
  const handlePointerDown = (e: ReactPointerEvent<HTMLDivElement>) => {
    const rect = e.currentTarget.getBoundingClientRect();
    const x = e.clientX - rect.left;
    onSeek(Math.max(0, Math.min(1, x / rect.width)));
    triggerVibration(10);
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
  };
  const handlePointerMove = (e: ReactPointerEvent<HTMLDivElement>) => {
    if (e.buttons !== 1) return;
    const rect = e.currentTarget.getBoundingClientRect();
    const x = e.clientX - rect.left;
    onScrub(Math.max(0, Math.min(1, x / rect.width)));
  };

  return (
    <div
      className="relative w-full h-8 mb-2 z-10 px-4 cursor-pointer touch-none"
      onPointerDown={handlePointerDown}
      onPointerMove={handlePointerMove}
    >
      {/* Base layer — dim bars, always visible */}
      <div className="absolute inset-0 px-4 flex items-center justify-center gap-1">
        {WAVE_HEIGHTS.map((h, i) => (
          <div
            key={`b-${i}`}
            className={`flex-1 rounded-full bg-gray-400/50 ${isPlaying ? "animate-waveform" : ""}`}
            style={{
              minHeight: "4px",
              maxWidth: "4px",
              height: `${h * 4}px`,
              animationDuration: `${1 + (i % 4) * 0.2}s`,
              animationDelay: `${(i % 5) * 0.1}s`,
              willChange: isPlaying ? "transform" : "auto",
              transform: "translateZ(0)",
            }}
          />
        ))}
      </div>

      {/* Fill layer — same bars, but coloured. The parent updates this
          element's clip-path inside its rAF loop to reveal progress. */}
      <div
        ref={progressFillRef}
        aria-hidden
        className="absolute inset-0 px-4 flex items-center justify-center gap-1 pointer-events-none"
        style={{ clipPath: "inset(0 100% 0 0)", willChange: "clip-path" }}
      >
        {WAVE_HEIGHTS.map((h, i) => (
          <div
            key={`f-${i}`}
            className={`flex-1 rounded-full bg-gray-800 ${isPlaying ? "animate-waveform" : ""}`}
            style={{
              minHeight: "4px",
              maxWidth: "4px",
              height: `${h * 4}px`,
              animationDuration: `${1 + (i % 4) * 0.2}s`,
              animationDelay: `${(i % 5) * 0.1}s`,
              willChange: isPlaying ? "transform" : "auto",
              transform: "translateZ(0)",
            }}
          />
        ))}
      </div>
    </div>
  );
});

const bounceTransition = {
  type: "spring",
  stiffness: 140,
  damping: 12,
  mass: 0.82
};

const getLyricsForSong = (title: string) => {
  switch (title) {
    case "Day light":
      return [
        { time: 0, text: "(Instrumental Intro)" },
        { time: 8, text: "Walking through the early morning fog" },
        { time: 16, text: "Hearing footsteps of the wandering guide" },
        { time: 24, text: "And the day light breaks the golden sky" },
        { time: 32, text: "Suddenly we feel so alive..." },
        { time: 41, text: "Oooh, the warm sun on my face" },
        { time: 50, text: "Time and space are running out of phase" },
        { time: 59, text: "(Warm Synthesizer Solo)" },
        { time: 70, text: "Watching shadows dance upon the floor" },
        { time: 78, text: "Every moment opens up a new door" },
        { time: 86, text: "And the day light breaks the golden sky" },
        { time: 94, text: "Suddenly we feel so alive..." },
        { time: 104, text: "Oooh, the warm sun on my face" },
        { time: 112, text: "Time and space are running out of phase" },
        { time: 121, text: "(Exclusive Audio Output Solo)" },
        { time: 135, text: "Let the light in..." },
        { time: 145, text: "Sun on my face..." },
        { time: 155, text: "(Outro fading softly)" },
      ];
    case "Forgotten":
      return [
        { time: 0, text: "(Melancholic Acoustic Guitar)" },
        { time: 10, text: "In the shadow of a library bookshelf..." },
        { time: 19, text: "Dusty pages of the stories we left behind" },
        { time: 28, text: "Are we just a program, forgotten in time?" },
        { time: 37, text: "A nostalgic wave playing in the dark" },
        { time: 46, text: "Hoping for a tiny spark" },
        { time: 55, text: "(Violin Interlude)" },
        { time: 68, text: "Memories fade into the background white noise" },
        { time: 77, text: "But I can still hear your beautiful voice" },
        { time: 86, text: "In the shadow of a library bookshelf..." },
        { time: 95, text: "Are we just a program, forgotten in time?" },
        { time: 105, text: "(Soft Cello Outro)" },
      ];
    case "Dreams":
      return [
        { time: 0, text: "(Dreamy Ethereal Pads)" },
        { time: 12, text: "I had a dream of an endless neon beach" },
        { time: 22, text: "Under waves of clean, low-latency stream" },
        { time: 31, text: "Floating high into a perfect soundscape state" },
        { time: 40, text: "No more jitter, no more distortion" },
        { time: 49, text: "Just you, me, and infinite resolution" },
        { time: 58, text: "(Lush Wave Synth Solo)" },
        { time: 72, text: "I can feel the sub-bass deep in my chest" },
        { time: 81, text: "This is where the mind finally comes to rest" },
        { time: 90, text: "Under waves of clean, low-latency stream" },
        { time: 100, text: "Floating high into a perfect soundscape state" },
        { time: 110, text: "(Gentle Ocean Wave Effects)" },
      ];
    case "Horizon":
      return [
        { time: 0, text: "(Uplifting Electronic Chords)" },
        { time: 10, text: "Eyes fixed on the distant line" },
        { time: 18, text: "Where the sea meets the sky so fine" },
        { time: 26, text: "We are chasing after the morning sun" },
        { time: 34, text: "The long journey has just begun" },
        { time: 42, text: "Cross the horizon, break the barrier" },
        { time: 50, text: "Making the heavy frequency sound clearer" },
        { time: 58, text: "(Energetic Trance Build-Up)" },
        { time: 72, text: "Eyes fixed on the distant line" },
        { time: 80, text: "The long journey has just begun" },
        { time: 88, text: "Cross the horizon, feel the vibe design" },
        { time: 100, text: "(Guitar Fade-out solo)" },
      ];
    case "Cassette":
      return [
        { time: 0, text: "(Warm Analog Tape Hiss & Piano)" },
        { time: 9, text: "Rewind the tape, let it play once more" },
        { time: 18, text: "Warm analog feel that I still adore" },
        { time: 27, text: "Clicking mechanical keys, magnetic reels" },
        { time: 36, text: "You know exactly how the memory feels" },
        { time: 45, text: "Press play, let the cassette tape roll" },
        { time: 54, text: "Restoring the harmony deep in your soul" },
        { time: 63, text: "(Classic Fender Rhodes Solo)" },
        { time: 78, text: "Press play, let the cassette tape roll" },
        { time: 87, text: "Restoring the harmony deep in your soul" },
        { time: 96, text: "(Tape Stops - Mechanical Click)" },
      ];
    case "Crimson":
      return [
        { time: 0, text: "(Bold Brass and Bass Build)" },
        { time: 10, text: "The sky turns crimson, blood-red hue" },
        { time: 19, text: "Reflecting feelings that I had for you" },
        { time: 28, text: "In the depth of the crimson sunset glow" },
        { time: 37, text: "There is a song that we used to know" },
        { time: 46, text: "(Driving Bassline Section)" },
        { time: 59, text: "Reflecting feelings that I had for you" },
        { time: 68, text: "In the depth of the crimson sunset glow" },
        { time: 78, text: "(Dynamic Brass Outro)" },
      ];
    case "Phantom":
      return [
        { time: 0, text: "(Dark Techno Synth Plucks)" },
        { time: 10, text: "A phantom presence in the stereo field" },
        { time: 20, text: "Underneath the mask that is finally revealed" },
        { time: 30, text: "You hear the echo of a forgotten song" },
        { time: 40, text: "But you don't know where you belong" },
        { time: 50, text: "(Hypnotic Arpeggiated Climax)" },
        { time: 65, text: "A phantom presence in the stereo field" },
        { time: 75, text: "Echoes of songs where we belong..." },
        { time: 85, text: "(Sub-bass Outro)" },
      ];
    default:
      return [
        { time: 0, text: "(High-fidelity Audio Streaming)" },
        { time: 10, text: "Experiencing pure natural frequencies" },
        { time: 20, text: "Let the stereo soundstage fill the room" },
        { time: 30, text: "Clear highs, deep lows, absolute definition..." },
        { time: 40, text: "Enjoying the ultimate audiophile session" },
      ];
  }
};

const getLyricsColorsForSong = (title: string) => {
  switch (title) {
    case "Day light":
      return {
        activeText: "text-amber-600 border-amber-400 font-extrabold",
        indicator: "bg-amber-100 border-amber-300"
      };
    case "Forgotten":
      return {
        activeText: "text-blue-600 border-blue-400 font-extrabold",
        indicator: "bg-blue-100 border-blue-300"
      };
    case "Dreams":
      return {
        activeText: "text-purple-600 border-purple-400 font-extrabold",
        indicator: "bg-purple-100 border-purple-300"
      };
    case "Horizon":
      return {
        activeText: "text-teal-600 border-teal-400 font-extrabold",
        indicator: "bg-teal-100 border-teal-300"
      };
    case "Cassette":
      return {
        activeText: "text-orange-600 border-orange-400 font-extrabold",
        indicator: "bg-orange-100 border-orange-300"
      };
    case "Crimson":
      return {
        activeText: "text-rose-600 border-rose-400 font-extrabold",
        indicator: "bg-rose-100 border-rose-300"
      };
    case "Phantom":
      return {
        activeText: "text-violet-600 border-violet-400 font-extrabold",
        indicator: "bg-violet-100 border-violet-300"
      };
    default:
      return {
        activeText: "text-slate-800 border-slate-400 font-extrabold",
        indicator: "bg-slate-100 border-slate-300"
      };
  }
};

interface Props {
  song: Song;
  songs: Song[];
  activeIndex: number;
  onSelect: (index: number) => void;
  isPlaying: boolean;
  onTogglePlay: () => void;
  onBack: () => void;
  onNext: () => void;
  onPrev: () => void;
}

export function PlayerScreen({
  song,
  songs,
  activeIndex,
  onSelect,
  isPlaying,
  onTogglePlay,
  onBack,
  onNext,
  onPrev,
}: Props) {
  // -------------------------------------------------------------------------
  // Animation refs — vinyl + grooves + progress fill + time text are all
  // driven directly by a single requestAnimationFrame loop. No motion values,
  // no springs, no chained useTransform — each derived element gets a single
  // style.transform write per frame on the compositor thread.
  // -------------------------------------------------------------------------
  const vinylRef    = useRef<HTMLDivElement>(null);
  const groove1Ref  = useRef<HTMLDivElement>(null);
  const groove2Ref  = useRef<HTMLDivElement>(null);
  const groove3Ref  = useRef<HTMLDivElement>(null);
  const groove4Ref  = useRef<HTMLDivElement>(null);
  const progressFillRef = useRef<HTMLDivElement>(null);
  const timeTextRef = useRef<HTMLParagraphElement>(null);

  const rotationRef = useRef(0);
  const velocityRef = useRef(0);
  const lastSecondRef = useRef(-1);

  const [isBitPerfect, setIsBitPerfect] = useState(() => {
    if (typeof window !== "undefined") {
      const saved = localStorage.getItem("isBitPerfect");
      if (saved !== null) return saved === "true";
    }
    return false;
  });

  useEffect(() => {
    if (typeof window !== "undefined") {
      localStorage.setItem("isBitPerfect", String(isBitPerfect));
    }
  }, [isBitPerfect]);

  const lyricsContainerRef = useRef<HTMLDivElement>(null);
  const [showQueue, setShowQueue] = useState(false);
  const [showInfo, setShowInfo] = useState(false);
  const [showEq, setShowEq] = useState(false);
  const [showSettings, setShowSettings] = useState(false);
  const [showLyrics, setShowLyrics] = useState(false);
  const [hapticIntensity, setHapticIntensity] = useState<
    "off" | "light" | "strong"
  >("strong");
  const [eqGains, setEqGains] = useState<number[]>([0, 0, 0, 0, 0]);

  const [volume, setVolume] = useState(0.65);
  const [usbDacConnected, setUsbDacConnected] = useState(false);

  // Load volume and DAC status on mount, and listen for hardware volume changes
  useEffect(() => {
    if (Capacitor.isNativePlatform()) {
      AndroidAudioEngine.getVolume().then((r: any) => {
        if (r?.volume != null) setVolume(r.volume);
      }).catch(() => {});
      
      const volListener = AndroidAudioEngine.addListener('volumeChanged', (payload: any) => {
        if (payload?.volume != null) setVolume(payload.volume);
      });
      
      AndroidAudioEngine.isUsbDacConnected().then((r: any) => {
        setUsbDacConnected(!!r?.connected);
      }).catch(() => {});
      
      return () => {
        volListener.then((l: any) => l.remove()).catch(() => {});
      };
    }
  }, []);

  // `progress` (state) is only used by lyric scrubbing and persistence.
  // The visual fill + time text never read it — they read progressRef directly.
  const [progress, setProgress] = useState(() => {
    if (typeof window !== "undefined") {
      const saved = localStorage.getItem("playbackProgress");
      if (saved !== null) {
        const val = Number(saved);
        if (!isNaN(val) && val >= 0 && val <= 1) {
          return val;
        }
      }
    }
    return 0;
  });

  const progressRef    = useRef(progress);
  const isPlayingRef   = useRef(isPlaying);
  const onNextRef      = useRef(onNext);
  const lastPersistRef = useRef(0);
  const lastSyncRef = useRef(0);

  // Keep refs aligned with the latest props/state without forcing the rAF to
  // unsubscribe and resubscribe.
  useEffect(() => { isPlayingRef.current = isPlaying; }, [isPlaying]);
  useEffect(() => { onNextRef.current    = onNext;    }, [onNext]);

  const durationSRef = useRef(song.duration ? song.duration / 1000 : 165);
  useEffect(() => {
    durationSRef.current = song.duration ? song.duration / 1000 : 165;
  }, [song.duration]);

  // Imperatively reflect a programmatic progress change (scrubbing, song
  // change) onto the compositor without waiting for the next rAF tick.
  const applyProgressToDom = useCallback((value: number) => {
    if (progressFillRef.current) {
      progressFillRef.current.style.clipPath =
        `inset(0 ${(1 - value) * 100}% 0 0)`;
    }
    if (timeTextRef.current) {
      const seconds = Math.floor(value * durationSRef.current);
      lastSecondRef.current = seconds;
      const totalSeconds = Math.floor(durationSRef.current);
      timeTextRef.current.textContent =
        `${Math.floor(seconds / 60)}:${(seconds % 60).toString().padStart(2, "0")} / ${Math.floor(totalSeconds / 60)}:${(totalSeconds % 60).toString().padStart(2, "0")}`;
    }
  }, []);

  useEffect(() => {
    progressRef.current = progress;
    applyProgressToDom(progress);
  }, [progress, applyProgressToDom]);

  // Reset progress whenever the active song changes.
  const initialSongRef = useRef<string | undefined>(song?.id);
  useEffect(() => {
    if (song && initialSongRef.current !== song.id) {
      progressRef.current = 0;
      applyProgressToDom(0);
      setProgress(0);
      initialSongRef.current = song.id;
    }
  }, [song, applyProgressToDom]);

  // Online lyrics fetching
  const [currentLyrics, setCurrentLyrics] = useState<{time: number; text: string}[]>([]);
  const [lyricsLoading, setLyricsLoading] = useState(false);

  useEffect(() => {
    let cancelled = false;
    setCurrentLyrics([]);
    setLyricsLoading(true);

    fetchLyrics(song.artist, song.title, song.duration || 165000)
      .then((data) => {
        if (cancelled) return;
        if (data.synced && data.synced.length > 0) {
          setCurrentLyrics(data.synced.map(l => ({ time: l.timeMs / 1000, text: l.text })));
        } else if (data.plain) {
          // Fall back to plain lyrics as a single block
          setCurrentLyrics([{ time: 0, text: data.plain }]);
        }
      })
      .catch(() => {})
      .finally(() => { if (!cancelled) setLyricsLoading(false); });

    return () => { cancelled = true; };
  }, [song.id, song.title, song.artist]);

  // On-demand cover art extraction for songs without coverUrl
  const [localCoverUrl, setLocalCoverUrl] = useState<string>('');
  useEffect(() => {
    if (song.coverUrl) {
      setLocalCoverUrl(song.coverUrl);
      return;
    }
    if (!song.filePath || !Capacitor.isNativePlatform()) {
      setLocalCoverUrl('');
      return;
    }
    let cancelled = false;
    AndroidAudioEngine.getCoverArt({ filePath: song.filePath })
      .then((r: any) => {
        if (cancelled) return;
        if (r?.coverUrl) {
          setLocalCoverUrl(Capacitor.convertFileSrc(r.coverUrl));
        } else {
          setLocalCoverUrl('');
        }
      })
      .catch(() => { if (!cancelled) setLocalCoverUrl(''); });
    return () => { cancelled = true; };
  }, [song.id, song.coverUrl, song.filePath]);

  const currentTime = progress * (song.duration ? song.duration / 1000 : 165);
  const activeIdx = currentLyrics.reduce(
    (acc, item, idx) => (item.time <= currentTime ? idx : acc),
    0
  );

  useEffect(() => {
    if (showLyrics && lyricsContainerRef.current) {
      const activeEl = lyricsContainerRef.current.querySelector('[data-active="true"]');
      if (activeEl) {
        activeEl.scrollIntoView({ behavior: 'smooth', block: 'center' });
      }
    }
  }, [activeIdx, showLyrics, song.id]);

  const triggerVibration = (pattern: number | number[] = 10) => {
    if (hapticIntensity === "off") return;
    if (typeof window !== "undefined" && "vibrate" in navigator) {
      if (hapticIntensity === "light") {
        const lightPattern =
          typeof pattern === "number"
            ? Math.max(1, Math.floor(pattern / 2))
            : pattern.map((p) => Math.max(1, Math.floor(p / 2)));
        navigator.vibrate(lightPattern);
      } else {
        navigator.vibrate(pattern);
      }
    }
  };

  useEffect(() => {
    if (Capacitor.isNativePlatform()) {
      AndroidAudioEngine.setAudioMode({ bitPerfect: isBitPerfect });
    }
  }, [isBitPerfect]);

  // MediaSession metadata — only update on song change, not on progress
  useEffect(() => {
    if ("mediaSession" in navigator) {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: song.title,
        artist: song.artist,
        album: "Audiophile Edition",
        artwork: song.coverUrl ? [{ src: song.coverUrl, sizes: "512x512", type: "image/jpeg" }] : [],
      });

      navigator.mediaSession.setActionHandler("play", onTogglePlay);
      navigator.mediaSession.setActionHandler("pause", onTogglePlay);
      navigator.mediaSession.setActionHandler("previoustrack", onPrev);
      navigator.mediaSession.setActionHandler("nexttrack", onNext);
    }
    
    if (Capacitor.isNativePlatform()) {
      AndroidAudioEngine.setMetadata({
        title: song.title,
        artist: song.artist,
        album: song.album || "Audiophile Edition",
        duration: 165000
      });
    }
  }, [song, onTogglePlay, onPrev, onNext]);

  // Position state — throttled, only updates every 2 seconds
  useEffect(() => {
    if ("mediaSession" in navigator && navigator.mediaSession.setPositionState) {
      try {
        const calculatedPosition = Math.min(Math.max(0, progress * 165), 164.99);
        if (!isNaN(calculatedPosition)) {
          navigator.mediaSession.setPositionState({
            duration: 165,
            playbackRate: 1,
            position: calculatedPosition,
          });
        }
      } catch (err) {
        // ignore
      }
    }
  }, [Math.floor(progress * 82)]);  // ~every 2 seconds

  useEffect(() => {
    if ("mediaSession" in navigator) {
      navigator.mediaSession.playbackState = isPlaying ? "playing" : "paused";
    }
    if (Capacitor.isNativePlatform()) {
      AndroidAudioEngine.setPlaybackState({
        isPlaying: isPlaying,
        position: Math.floor(progressRef.current * 165000)
      });
    }
  }, [isPlaying]);

  // -------------------------------------------------------------------------
  // Single rAF loop — drives vinyl rotation, four groove rotations, the
  // progress clip-path, and the time-readout text directly via refs. React
  // is never asked to render on the animation timeline.
  // -------------------------------------------------------------------------
  useEffect(() => {
    let raf = 0;
    let lastTs: number | null = null;

    const tick = (now: number) => {
      const delta = lastTs == null ? 16 : now - lastTs;
      lastTs = now;

      // --- Vinyl + grooves ---
      const targetVel = isPlayingRef.current ? 120 : 0;
      // Exponential smoothing — frame-rate independent, no spring overhead.
      const smoothing = 1 - Math.exp(-delta / 1200);
      velocityRef.current += (targetVel - velocityRef.current) * smoothing;
      rotationRef.current += velocityRef.current * (delta / 1000);

      const r = rotationRef.current;
      // Each transform write is one compositor message — no layout, no paint.
      if (vinylRef.current)
        vinylRef.current.style.transform = `translate3d(0,0,0) rotate(${r}deg)`;
      if (groove1Ref.current)
        groove1Ref.current.style.transform = `rotate(${r * 1.5}deg)`;
      if (groove2Ref.current)
        groove2Ref.current.style.transform = `rotate(${r * 0.5}deg)`;
      if (groove3Ref.current)
        groove3Ref.current.style.transform = `rotate(${-r * 0.8}deg)`;
      if (groove4Ref.current)
        groove4Ref.current.style.transform = `rotate(${r * 1.5}deg)`;

      // --- Progress ---
      if (isPlayingRef.current) {
        progressRef.current = Math.min(
          progressRef.current + delta / 1000 / durationSRef.current,
          1
        );

        // Clip-path width — single composited write per frame.
        if (progressFillRef.current) {
          progressFillRef.current.style.clipPath =
            `inset(0 ${(1 - progressRef.current) * 100}% 0 0)`;
        }

        // Time text — only mutate when the integer second changes.
        const seconds = Math.floor(progressRef.current * durationSRef.current);
        if (seconds !== lastSecondRef.current && timeTextRef.current) {
          lastSecondRef.current = seconds;
          const totalSeconds = Math.floor(durationSRef.current);
          timeTextRef.current.textContent =
            `${Math.floor(seconds / 60)}:${(seconds % 60).toString().padStart(2, "0")} / ${Math.floor(totalSeconds / 60)}:${(totalSeconds % 60).toString().padStart(2, "0")}`;
        }

        // End-of-track → next song. Done in rAF so we never miss a frame.
        if (progressRef.current >= 1) {
          progressRef.current = 0;
          onNextRef.current();
        }

        // Persist to localStorage at ~1 Hz to save battery/IO
        if (now - lastPersistRef.current > 1000) {
          lastPersistRef.current = now;
          try {
            localStorage.setItem("playbackProgress", String(progressRef.current));
          } catch { /* quota / private mode — ignore */ }
        }

        // Push state for lyrics sync at 5Hz (~200ms) to ensure smooth tracking
        if (now - lastSyncRef.current > 200) {
          lastSyncRef.current = now;
          setProgress(progressRef.current);
        }
      }

      raf = requestAnimationFrame(tick);
    };

    raf = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(raf);
  }, []);

  return (
    <div className="h-full flex flex-col justify-between relative w-full pt-8 pb-6 bg-[#F0F3F8] overflow-hidden">
      {/* Header */}
      <div className="flex items-center justify-between w-[90vw] max-w-xs mx-auto pb-4 shrink-0 relative z-30">
        <motion.button
          whileTap={{ scale: 0.85 }}
          onClick={() => {
            triggerVibration(15);
            onBack();
          }}
          className="p-2 text-gray-800 rounded-full hover:bg-black/5 transition-colors active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff]"
        >
          <ChevronLeft size={28} />
        </motion.button>

        <motion.button
          whileTap={{ scale: 0.85 }}
          onClick={() => {
            triggerVibration(15);
            setShowSettings(true);
          }}
          className="p-2 text-gray-800 rounded-full hover:bg-black/5 transition-colors active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff]"
        >
          <Settings size={28} />
        </motion.button>
      </div>

      {/* Turntable Canvas */}
      <div className="flex-1 flex flex-col justify-center items-center w-full min-h-0 mb-4 z-10">
        <motion.div
          onPanEnd={(event, info) => {
            if (
              info.offset.y > 50 &&
              Math.abs(info.offset.y) > Math.abs(info.offset.x)
            ) {
              triggerVibration(15);
              onBack();
            } else if (
              info.offset.x < -50 &&
              Math.abs(info.offset.x) > Math.abs(info.offset.y)
            ) {
              triggerVibration(15);
              setShowQueue(true);
            }
          }}
          className="px-6 relative shrink flex justify-center w-full touch-none"
        >
          <div className="w-[90%] max-w-[320px] aspect-square bg-[#F0F3F8] rounded-[40px] shadow-[15px_15px_30px_#d9dde6,-15px_-15px_30px_#ffffff] relative p-4 flex items-center justify-center overflow-hidden">
            {/* Subtle Corner Details / Screws */}
            <div className="absolute top-4 left-4 w-5 h-5 rounded-full bg-[#E5E9F0] shadow-inner flex items-center justify-center">
              <div className="w-1.5 h-1.5 rounded-full bg-gray-300" />
            </div>
            <div className="absolute bottom-4 left-4 w-5 h-5 rounded-full bg-[#E5E9F0] shadow-inner flex flex-wrap items-center justify-center gap-1">
              <div className="w-1.5 h-1.5 rounded-full bg-gray-300" />
            </div>
            <div className="absolute top-4 right-4 w-5 h-5 rounded-full bg-[#E5E9F0] shadow-inner flex items-center justify-center">
              <div className="w-1.5 h-1.5 rounded-full bg-gray-300" />
            </div>

            {/* Vinyl Record — driven imperatively by the rAF loop above. */}
            <div
              ref={vinylRef}
              onClick={() => triggerVibration([10, 30, 10])}
              className="w-[85%] h-[85%] rounded-full bg-[#111] shadow-2xl relative border-[6px] border-gray-900 flex items-center justify-center overflow-hidden cursor-pointer"
              style={{ willChange: "transform", transform: "translate3d(0,0,0)", backfaceVisibility: "hidden" }}
            >
              {/* Grooves — each gets one transform write per frame, no springs. */}
              <div ref={groove1Ref} style={{ willChange: "transform", backfaceVisibility: "hidden" }} className="absolute w-[95%] h-[95%] rounded-full vinyl-groove" />
              <div ref={groove2Ref} style={{ willChange: "transform", backfaceVisibility: "hidden" }} className="absolute w-[80%] h-[80%] rounded-full vinyl-groove-slow" />
              <div ref={groove3Ref} style={{ willChange: "transform", backfaceVisibility: "hidden" }} className="absolute w-[65%] h-[65%] rounded-full vinyl-groove-reverse" />
              <div ref={groove4Ref} style={{ willChange: "transform", backfaceVisibility: "hidden" }} className="absolute w-[50%] h-[50%] rounded-full vinyl-groove" />

              {/* Center Label (Album Art) */}
              <div className="w-[30%] h-[30%] rounded-full bg-white relative z-10 border-4 border-[#1A1A1A] overflow-hidden flex items-center justify-center shadow-inner">
                {localCoverUrl ? (
                  <img
                    src={localCoverUrl}
                    className="w-full h-full object-cover"
                    alt="Album"
                    draggable={false}
                  />
                ) : (
                  <div className="w-full h-full bg-gradient-to-br from-gray-300 via-gray-500 to-gray-700" />
                )}
                <div className="absolute w-2 h-2 bg-[#F0F3F8] shadow-sm rounded-full z-20 border-[0.5px] border-gray-300" />
              </div>
            </div>

            {/* Record Player Arm */}
            <div
              className="absolute top-[10%] right-[6%] w-[12%] h-[40%] origin-[50%_15%] transition-transform duration-700 ease-in-out z-20"
              style={{ transform: isPlaying ? "rotate(18deg)" : "rotate(0deg)" }}
            >
              {/* Pivot */}
              <div className="absolute top-0 right-0 w-10 h-10 rounded-full bg-[#E5E9F0] shadow-[3px_3px_6px_#c3c6cd,-3px_-3px_6px_#ffffff] border-2 border-white flex items-center justify-center z-20">
                <div className="w-4 h-4 bg-gray-400 rounded-full shadow-inner" />
              </div>
              {/* Arm pole */}
              <div className="absolute top-4 right-[16px] w-[6px] h-[90%] bg-gradient-to-r from-gray-300 to-gray-500 shadow-[2px_2px_4px_rgba(0,0,0,0.1)] rounded-full origin-top" />
              {/* Headshell offset */}
              <div className="absolute bottom-[-10%] right-[6px] w-[90%] h-[30%] bg-[#E5E9F0] shadow-md rounded-sm transform rotate-[15deg] border border-gray-100 flex justify-center">
                {/* Stylus */}
                <div className="w-0.5 h-2 bg-red-400 absolute bottom-[-4px] right-[4px] rounded-full" />
              </div>
            </div>
          </div>
        </motion.div>

        {/* Track Info */}
        <div className="text-center mt-6 mb-3 min-h-[56px] flex flex-col items-center justify-center relative shrink-0">
          <h2 className="text-[24px] font-bold text-gray-800 tracking-tight leading-tight">
            {song.title}
          </h2>
          <p className="text-gray-500 text-sm mt-0.5">{song.artist}</p>
          <p className="text-gray-400 text-[11px] mt-1 font-bold tracking-wide uppercase">
            {song.album || "Audiophile Edition"}
          </p>
        </div>

        {/* Secondary Controls (EQ, Queue, Info, Lyrics) */}
        <div className="flex items-center justify-center gap-6 mt-1 z-10 relative shrink-0">
          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => {
              if (!isBitPerfect) {
                triggerVibration(15);
                setShowEq(true);
              }
            }}
            className={`p-3 rounded-full transition-all ${isBitPerfect ? "text-gray-300 bg-[#F0F3F8] shadow-none opacity-50 cursor-not-allowed" : "text-gray-400 bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff] hover:text-gray-800 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff]"}`}
          >
            <SlidersHorizontal size={18} />
          </motion.button>
          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => {
              triggerVibration(15);
              setShowQueue(true);
            }}
            className="p-3 text-gray-400 bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff] rounded-full hover:text-gray-800 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] transition-all"
          >
            <ListMusic size={18} />
          </motion.button>
          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => {
              triggerVibration(15);
              setShowLyrics(true);
            }}
            className="p-3 text-gray-400 bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff] rounded-full hover:text-gray-800 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] transition-all"
          >
            <AlignLeft size={18} />
          </motion.button>
          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => {
              triggerVibration(15);
              setShowInfo(true);
            }}
            className="p-3 text-gray-400 bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff] rounded-full hover:text-gray-800 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] transition-all"
          >
            <Info size={18} />
          </motion.button>
        </div>
      </div>

      {/* Custom Waveform & Bottom Controls Wrapper */}
      <div className="relative w-[90%] max-w-sm mx-auto flex flex-col items-center z-10 shrink-0">

        {/* Audio Routing Toggle Pill */}
        <div className="w-[50vw] max-w-[180px] flex bg-[#E5E9F0] p-1 rounded-[24px] shadow-[inset_2px_2px_4px_#caced6,inset_-2px_-2px_4px_#ffffff] mb-4">
          <motion.button
            whileTap={{ scale: 0.9 }}
            onClick={() => {
              if (typeof window !== "undefined" && Capacitor.isNativePlatform()) {
                AndroidAudioEngine.requestUsbPermission().then((res: any) => {
                  if (res?.success) {
                    setUsbDacConnected(true);
                    setIsBitPerfect(true);
                    triggerVibration(10);
                  }
                }).catch((e: any) => {
                  alert(e.message || "Failed to access USB DAC.");
                });
              } else {
                if (!usbDacConnected) return;
                triggerVibration(10);
                setIsBitPerfect(true);
              }
            }}
            className={`flex-1 py-1.5 rounded-[20px] text-[10px] font-bold transition-all uppercase tracking-wider ${
              !usbDacConnected && !Capacitor.isNativePlatform()
                ? "text-gray-300 cursor-not-allowed opacity-50"
                : isBitPerfect
                  ? "bg-[#F0F3F8] shadow-[2px_2px_4px_#d9dde6,-2px_-2px_4px_#ffffff] text-emerald-600"
                  : "text-gray-400 hover:text-gray-600"
            }`}
          >
            Bit-Perfect
          </motion.button>
          <motion.button
            whileTap={{ scale: 0.9 }}
            onClick={() => {
              triggerVibration(10);
              setIsBitPerfect(false);
            }}
            className={`flex-1 py-1.5 rounded-[20px] text-[10px] font-bold transition-all uppercase tracking-wider ${!isBitPerfect ? "bg-[#F0F3F8] shadow-[2px_2px_4px_#d9dde6,-2px_-2px_4px_#ffffff] text-gray-800" : "text-gray-400 hover:text-gray-600"}`}
          >
            DSP
          </motion.button>
        </div>

        {/* Volume Slider */}
        <div className="w-full flex items-center justify-center gap-4 mb-3">
          <Volume1 size={16} className="text-gray-400" />
          <div
            className="h-3 flex-1 bg-[#E5E9F0] shadow-[inset_2px_2px_4px_#caced6,inset_-2px_-2px_4px_#ffffff] rounded-full relative flex items-center cursor-pointer touch-none"
            onPointerDown={(e) => {
              const rect = e.currentTarget.getBoundingClientRect();
              const x = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
              setVolume(x);
              if (Capacitor.isNativePlatform()) AndroidAudioEngine.setVolume({ volume: x });
              triggerVibration(5);
              (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
            }}
            onPointerMove={(e) => {
              if (e.buttons !== 1) return;
              const rect = e.currentTarget.getBoundingClientRect();
              const x = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
              setVolume(x);
              if (Capacitor.isNativePlatform()) AndroidAudioEngine.setVolume({ volume: x });
            }}
          >
            <div className="h-full bg-gradient-to-r from-gray-300 to-gray-400 rounded-full" style={{ width: `${volume * 100}%` }} />
            <div
              className="w-5 h-5 rounded-full bg-[#F0F3F8] shadow-[2px_2px_4px_#caced6,-2px_-2px_4px_#ffffff] absolute -translate-x-1/2 active:shadow-[inset_2px_2px_4px_#caced6,inset_-2px_-2px_4px_#ffffff]"
              style={{ left: `${volume * 100}%` }}
            />
          </div>
          <Volume2 size={16} className="text-gray-400" />
        </div>

        {/* Waveform — twin-stack with a clip-path overlay. The fill layer
            on top is updated imperatively by the rAF loop, so React never
            re-renders to animate the bar progression. */}
        <WaveformBars
          isPlaying={isPlaying}
          progressFillRef={progressFillRef}
          onSeek={(value) => {
            progressRef.current = value;
            applyProgressToDom(value);
            setProgress(value);
            if (Capacitor.isNativePlatform()) {
              AndroidAudioEngine.seekTo({ position: Math.floor(value * (song.duration || 165000)) });
            }
          }}
          onScrub={(value) => {
            progressRef.current = value;
            applyProgressToDom(value);
            if (Capacitor.isNativePlatform()) {
              AndroidAudioEngine.seekTo({ position: Math.floor(value * (song.duration || 165000)) });
            }
          }}
          triggerVibration={triggerVibration}
        />
        <p
          ref={timeTextRef}
          className="text-xs font-bold text-gray-800 font-mono tracking-widest mb-4 uppercase"
        >
          0:00 / 2:45
        </p>

        {/* Controls */}
        <div className="w-[90%] max-w-sm flex items-center justify-between px-2">
          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => triggerVibration(10)}
            className="text-gray-400 hover:text-gray-600 transition-colors p-2 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] rounded-full shrink-0"
          >
            <Shuffle size={20} />
          </motion.button>
          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => {
              triggerVibration(15);
              onPrev();
            }}
            className="w-[18%] max-w-[64px] aspect-[4/3] rounded-full bg-[#F0F3F8] shadow-[5px_5px_10px_#d9dde6,-5px_-5px_10px_#ffffff] flex items-center justify-center text-gray-600 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] transition-all"
          >
            <SkipBack size={20} className="fill-current" />
          </motion.button>

          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => {
              triggerVibration(25);
              onTogglePlay();
            }}
            className="w-[22%] max-w-[80px] aspect-square rounded-full bg-[#F0F3F8] shadow-[8px_8px_16px_#d9dde6,-8px_-8px_16px_#ffffff] flex items-center justify-center text-gray-800 active:shadow-[inset_4px_4px_8px_#d9dde6,inset_-4px_-4px_8px_#ffffff] transition-all relative overflow-hidden group"
          >
            {isPlaying ? (
              <Pause size={24} className="fill-current" />
            ) : (
              <Play size={24} className="fill-current ml-1" />
            )}
            {/* Subtle top indicator tick */}
            <div className="absolute top-2 w-1.5 h-1.5 bg-gray-800/10 rounded-full group-active:bg-gray-800/20" />
          </motion.button>

          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => {
              triggerVibration(15);
              onNext();
            }}
            className="w-[18%] max-w-[64px] aspect-[4/3] rounded-full bg-[#F0F3F8] shadow-[5px_5px_10px_#d9dde6,-5px_-5px_10px_#ffffff] flex items-center justify-center text-gray-600 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] transition-all"
          >
            <SkipForward size={20} className="fill-current" />
          </motion.button>
          <motion.button
            whileTap={{ scale: 0.85 }}
            onClick={() => triggerVibration(10)}
            className="text-gray-400 hover:text-gray-600 transition-colors p-2 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] rounded-full shrink-0"
          >
            <Repeat size={20} />
          </motion.button>
        </div>
      </div>

      {/* Queue Slide-up Modal — CSS transitions, no framer-motion */}
      <div
        className={`absolute inset-0 z-40 bg-black/30 transition-opacity duration-200 ${showQueue ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        onClick={() => setShowQueue(false)}
      />
      <div
        className={`absolute bottom-0 left-0 right-0 z-[60] bg-[#Eef1f6] rounded-t-[32px] shadow-[0px_-8px_20px_rgba(0,0,0,0.08)] pt-6 pb-12 px-5 overflow-hidden flex flex-col w-full max-h-[85vh] transition-opacity duration-300 ease-out ${showQueue ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        style={{ willChange: 'opacity' }}
      >
        <div className="flex justify-between items-center mb-4 px-1 shrink-0">
          <h3 className="font-bold text-gray-800 text-lg tracking-tight">Queue</h3>
          <button
            onClick={() => setShowQueue(false)}
            className="p-2 text-gray-500 rounded-full active:bg-black/5 transition-colors"
          >
            <X size={22} />
          </button>
        </div>

        <div className="flex-1 overflow-y-auto no-scrollbar px-1 pb-6 space-y-2">
          {songs.map((queueSong, idx) => {
            const isActive = idx === activeIndex;
            return (
              <div
                key={queueSong.id}
                onClick={() => {
                  triggerVibration(15);
                  onSelect(idx);
                  if (!isPlaying) onTogglePlay();
                }}
                className={`flex items-center p-3 rounded-2xl cursor-pointer transition-colors ${
                  isActive
                    ? "bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff]"
                    : "active:bg-black/5"
                }`}
              >
                <div className="w-11 h-11 rounded-xl overflow-hidden mr-3 shrink-0 bg-gray-200">
                  {queueSong.coverUrl ? (
                    <img src={queueSong.coverUrl} alt="" className="w-full h-full object-cover" draggable={false} />
                  ) : (
                    <div className="w-full h-full bg-gradient-to-br from-gray-300 to-gray-500" />
                  )}
                </div>
                <div className="flex-1 min-w-0">
                  <h4 className={`font-semibold text-sm truncate ${isActive ? "text-gray-900" : "text-gray-700"}`}>
                    {queueSong.title}
                  </h4>
                  <p className={`text-xs truncate mt-0.5 ${isActive ? "text-gray-500" : "text-gray-400"}`}>
                    {queueSong.artist}
                  </p>
                </div>
                {isActive && isPlaying && (
                  <div className="flex gap-0.5 items-end h-4 ml-2">
                    <div className="w-0.5 bg-gray-800 rounded-full animate-waveform" style={{ height: '8px', animationDuration: '0.8s' }} />
                    <div className="w-0.5 bg-gray-800 rounded-full animate-waveform" style={{ height: '12px', animationDuration: '0.6s', animationDelay: '0.2s' }} />
                    <div className="w-0.5 bg-gray-800 rounded-full animate-waveform" style={{ height: '6px', animationDuration: '0.7s', animationDelay: '0.1s' }} />
                  </div>
                )}
              </div>
            );
          })}
        </div>
      </div>

      {/* Info Slide-up Modal — CSS transitions */}
      <div
        className={`absolute inset-0 z-40 bg-black/30 transition-opacity duration-200 ${showInfo ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        onClick={() => setShowInfo(false)}
      />
      <div
        className={`absolute bottom-0 left-0 right-0 z-[60] bg-[#Eef1f6] rounded-t-[32px] shadow-[0px_-8px_20px_rgba(0,0,0,0.08)] pt-6 pb-12 px-5 w-full transition-opacity duration-300 ease-out ${showInfo ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        style={{ willChange: 'opacity' }}
      >
        <div className="flex justify-between items-center mb-5 px-1">
          <h3 className="font-bold text-gray-800 text-lg tracking-tight">Audio Stream</h3>
          <button onClick={() => setShowInfo(false)} className="p-2 text-gray-500 rounded-full active:bg-black/5">
            <X size={22} />
          </button>
        </div>
        <div className="space-y-3">
          {[
            ["Source Format", "FLAC (Lossless)"],
            ["Sample Rate", "44.1 kHz"],
            ["Bit Depth", "16-bit"],
            ["Audio Routing", isBitPerfect ? "Bit-Perfect Native" : "DSP Native"],
          ].map(([label, value]) => (
            <div key={label} className="flex justify-between items-center px-5 py-3.5 bg-[#F0F3F8] rounded-2xl border border-white/40">
              <span className="text-[10px] font-bold text-gray-500 tracking-[0.08em] uppercase">{label}</span>
              <span className={`font-mono text-xs font-bold tracking-tight ${label === "Audio Routing" && isBitPerfect ? "text-emerald-600" : "text-gray-800"}`}>{value}</span>
            </div>
          ))}
        </div>
      </div>

      {/* EQ Slide-up Modal — CSS transitions */}
      <div
        className={`absolute inset-0 z-40 bg-black/30 transition-opacity duration-200 ${showEq ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        onClick={() => setShowEq(false)}
      />
      <div
        className={`absolute bottom-0 left-0 right-0 z-[60] bg-[#Eef1f6] rounded-t-[32px] shadow-[0px_-8px_20px_rgba(0,0,0,0.08)] pt-6 pb-12 px-5 w-full transition-opacity duration-300 ease-out ${showEq ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        style={{ willChange: 'opacity' }}
      >
        <div className="flex justify-between items-center mb-6 px-1">
          <h3 className="font-bold text-gray-800 text-lg tracking-tight">5-Band EQ</h3>
          <button onClick={() => setShowEq(false)} className="p-2 text-gray-500 rounded-full active:bg-black/5">
            <X size={22} />
          </button>
        </div>
        <div className="flex justify-between items-end h-48 w-full px-2 gap-4">
          {["60", "230", "910", "3.6k", "14k"].map((freq, idx) => {
            const h = ((eqGains[idx] + 12) / 24) * 100;
            return (
              <div key={freq} className="flex flex-col items-center justify-end h-full">
                <div
                  className="h-40 w-5 bg-[#F0F3F8] shadow-[inset_2px_2px_4px_#d9dde6,inset_-2px_-2px_4px_#ffffff] rounded-full relative flex items-center justify-center cursor-pointer touch-none"
                  onPointerDown={(e) => {
                    const rect = e.currentTarget.getBoundingClientRect();
                    const y = Math.max(0, Math.min(1, (rect.bottom - e.clientY) / rect.height));
                    const newGains = [...eqGains];
                    newGains[idx] = (y - 0.5) * 24;
                    setEqGains(newGains);
                    if (Capacitor.isNativePlatform()) {
                      const mappedBands = [1, 3, 5, 7, 9];
                      AndroidAudioEngine.setEqBand({ band: mappedBands[idx], gainDb: newGains[idx] });
                    }
                    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
                  }}
                  onPointerMove={(e) => {
                    if (e.buttons !== 1) return;
                    const rect = e.currentTarget.getBoundingClientRect();
                    const y = Math.max(0, Math.min(1, (rect.bottom - e.clientY) / rect.height));
                    const newGains = [...eqGains];
                    newGains[idx] = (y - 0.5) * 24;
                    setEqGains(newGains);
                    if (Capacitor.isNativePlatform()) {
                      const mappedBands = [1, 3, 5, 7, 9];
                      AndroidAudioEngine.setEqBand({ band: mappedBands[idx], gainDb: newGains[idx] });
                    }
                  }}
                >
                  <div className="absolute bottom-1 w-3 rounded-full bg-gradient-to-t from-gray-300 to-gray-400" style={{ height: `${h}%` }} />
                  <div className="w-7 h-7 rounded-full bg-[#F0F3F8] shadow-[2px_2px_4px_#d9dde6,-2px_-2px_4px_#ffffff] absolute z-10" style={{ bottom: `calc(${h}% - 14px)` }} />
                </div>
                <span className="text-[10px] font-bold text-gray-400 mt-3 font-mono">{freq}</span>
              </div>
            );
          })}
        </div>
        <div className="mt-6 flex justify-center">
          <button
            onClick={() => {
              triggerVibration([10, 30, 20]);
              setEqGains([0, 0, 0, 0, 0]);
              if (Capacitor.isNativePlatform()) {
                const mappedBands = [1, 3, 5, 7, 9];
                mappedBands.forEach(band => {
                  AndroidAudioEngine.setEqBand({ band, gainDb: 0.0 });
                });
              }
            }}
            className="px-5 py-2.5 rounded-full bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff] font-bold text-sm text-gray-700 active:shadow-[inset_2px_2px_4px_#d9dde6,inset_-2px_-2px_4px_#ffffff]"
          >
            Reset EQ
          </button>
        </div>
      </div>
      {/* Settings Slide-up Modal — CSS transitions */}
      <div
        className={`absolute inset-0 z-40 bg-black/30 transition-opacity duration-200 ${showSettings ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        onClick={() => setShowSettings(false)}
      />
      <div
        className={`absolute bottom-0 left-0 right-0 z-[60] bg-[#Eef1f6] rounded-t-[32px] shadow-[0px_-8px_20px_rgba(0,0,0,0.08)] pt-6 pb-12 px-5 w-full transition-opacity duration-300 ease-out ${showSettings ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        style={{ willChange: 'opacity' }}
      >
        <div className="flex justify-between items-center mb-6 px-1">
          <h3 className="font-bold text-gray-800 text-lg tracking-tight">Settings</h3>
          <button onClick={() => setShowSettings(false)} className="p-2 text-gray-500 rounded-full active:bg-black/5">
            <X size={22} />
          </button>
        </div>
        <div className="space-y-6 px-1">
          <div className="flex flex-col gap-3">
            <span className="text-xs font-bold text-gray-500 uppercase tracking-widest">Haptic Feedback Intensity</span>
            <div className="flex gap-3">
              {(["off", "light", "strong"] as const).map((level) => (
                <button
                  key={level}
                  onClick={() => {
                    setHapticIntensity(level);
                    if (level !== "off" && typeof window !== "undefined" && "vibrate" in navigator) {
                      navigator.vibrate(level === "light" ? 5 : 15);
                    }
                  }}
                  className={`flex-1 py-3 rounded-2xl font-bold text-sm transition-colors capitalize ${hapticIntensity === level ? "bg-[#F0F3F8] shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] text-blue-600" : "bg-[#F0F3F8] shadow-[4px_4px_8px_#d9dde6,-4px_-4px_8px_#ffffff] text-gray-600 active:text-gray-800"}`}
                >
                  {level}
                </button>
              ))}
            </div>
          </div>
        </div>
      </div>

      {/* Lyrics Immersive View — CSS transitions */}
      <div
        className={`absolute inset-0 z-40 bg-black/30 transition-opacity duration-200 ${showLyrics ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        onClick={() => setShowLyrics(false)}
      />
      <div
        className={`absolute inset-x-0 bottom-0 top-0 z-[70] bg-[#F0F3F8] text-gray-800 flex flex-col h-full w-full overflow-hidden shadow-2xl transition-opacity duration-300 ease-out ${showLyrics ? 'opacity-100 pointer-events-auto' : 'opacity-0 pointer-events-none'}`}
        style={{ willChange: 'opacity' }}
      >
        {/* Header */}
        <div className="flex justify-between items-center px-6 pt-10 pb-4 shrink-0 bg-[#F0F3F8] z-10 border-b border-gray-200/60">
          <div className="text-left">
            <p className="text-gray-400 text-[10px] tracking-widest uppercase font-extrabold font-mono">Lyrics Sync</p>
            <h3 className="font-extrabold text-gray-800 text-base tracking-tight select-none truncate max-w-[200px]">
              {song.title}
            </h3>
            <p className="text-gray-500 text-xs font-semibold select-none truncate max-w-[200px]">{song.artist}</p>
          </div>
          <button
            onClick={() => setShowLyrics(false)}
            className="w-10 h-10 flex items-center justify-center bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff] text-gray-500 rounded-full active:text-gray-800 transition-colors border border-white/40"
          >
            <X size={18} />
          </button>
        </div>

        {/* Scrolling Lyrics Container */}
        <div
          ref={lyricsContainerRef}
          className="flex-1 overflow-y-auto no-scrollbar scroll-smooth px-6 py-4 space-y-4 pt-[8vh] pb-[20vh] select-none"
        >
          {lyricsLoading && (
            <p className="text-center text-gray-400 text-sm">Loading lyrics...</p>
          )}
          {!lyricsLoading && currentLyrics.length === 0 && (
            <p className="text-center text-gray-400 text-sm">No lyrics available</p>
          )}
          {currentLyrics.map((line, idx) => {
            const isActive = idx === activeIdx;
            return (
              <div
                key={idx}
                data-active={isActive ? "true" : "false"}
                onClick={() => {
                  triggerVibration(10);
                  const duration = song.duration ? song.duration / 1000 : 165;
                  const value = line.time / duration;
                  progressRef.current = value;
                  applyProgressToDom(value);
                  setProgress(value);
                }}
                className={`transition-all duration-300 ease-out cursor-pointer text-left py-4 px-5 rounded-[20px] font-sans select-none origin-left ${
                  isActive
                    ? "bg-[#F0F3F8] shadow-[inset_3px_3px_6px_#d9dde6,inset_-3px_-3px_6px_#ffffff] text-gray-900 font-extrabold text-[20px] opacity-100 border-l-4 border-gray-800"
                    : "text-gray-400 text-[16px] font-semibold opacity-60"
                }`}
              >
                {line.text}
              </div>
            );
          })}
        </div>

        {/* Floating Bottom Music Bar */}
        <div className="p-4 bg-gradient-to-t from-[#F0F3F8] via-[#F0F3F8]/95 to-transparent shrink-0">
          <div className="flex items-center justify-between px-5 py-3 bg-[#F0F3F8] shadow-[5px_5px_10px_#d9dde6,-5px_-5px_10px_#ffffff] rounded-[24px] border border-white/30 shrink-0 select-none">
            <div className="flex items-center gap-3">
              {localCoverUrl ? (
                <img src={localCoverUrl} className="w-10 h-10 rounded-full object-cover shadow-sm border border-white/40" />
              ) : (
                <div className="w-10 h-10 rounded-full bg-gradient-to-br from-gray-300 to-gray-500" />
              )}
              <div className="text-left">
                <p className="text-gray-800 text-sm font-bold truncate max-w-[140px]">{song.title}</p>
                <p className="text-gray-500 text-[11px] truncate max-w-[140px] font-medium">{song.artist}</p>
              </div>
            </div>
            <div className="flex items-center gap-4">
              <button onClick={() => { triggerVibration(10); onPrev(); }} className="text-gray-500 active:text-gray-800 transition-colors">
                <SkipBack size={18} />
              </button>
              <button
                onClick={() => { triggerVibration(15); onTogglePlay(); }}
                className="w-10 h-10 bg-[#F0F3F8] shadow-[3px_3px_6px_#d9dde6,-3px_-3px_6px_#ffffff] active:shadow-[inset_2px_2px_4px_#d9dde6,inset_-2px_-2px_4px_#ffffff] text-gray-700 rounded-full flex items-center justify-center transition-shadow"
              >
                {isPlaying ? <Pause size={16} fill="currentColor" /> : <Play size={16} fill="currentColor" className="ml-0.5" />}
              </button>
              <button onClick={() => { triggerVibration(10); onNext(); }} className="text-gray-500 active:text-gray-800 transition-colors">
                <SkipForward size={18} />
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
