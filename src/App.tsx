/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import { useState, useRef, useEffect, useCallback } from 'react';
import { ExploreScreen } from './components/ExploreScreen';
import { PlayerScreen } from './components/PlayerScreen';
import { songs as dummySongs } from './data';
import { Song } from './types';
import { motion, AnimatePresence } from 'motion/react';
import { registerPlugin, Capacitor } from '@capacitor/core';

const AndroidAudioEngine = registerPlugin<any>('AndroidAudioEngine');

// Color palette for generating cover gradients for scanned files
const COVER_COLORS = [
  'from-violet-400 to-purple-600',
  'from-rose-400 to-pink-600',
  'from-amber-400 to-orange-600',
  'from-emerald-400 to-teal-600',
  'from-sky-400 to-blue-600',
  'from-fuchsia-400 to-pink-600',
  'from-lime-400 to-green-600',
  'from-cyan-400 to-indigo-600',
];

function generateCoverUrl(index: number): string {
  // Use a deterministic color based on index for consistency
  return '';
}

export default function App() {
  const [currentView, setCurrentView] = useState<'explore' | 'player'>('explore');
  const [songs, setSongs] = useState<Song[]>(dummySongs);
  const [isScanning, setIsScanning] = useState(false);

  const [activeSongIndex, setActiveSongIndex] = useState(() => {
    if (typeof window !== "undefined") {
      const saved = localStorage.getItem("activeSongIndex");
      if (saved !== null) {
        const val = Number(saved);
        if (!isNaN(val) && val >= 0 && val < songs.length) {
          return val;
        }
      }
    }
    return 0;
  });

  const safeSetActiveSongIndex = (indexOrUpdater: number | ((prev: number) => number)) => {
    setActiveSongIndex((prev) => {
      const next = typeof indexOrUpdater === 'function' ? indexOrUpdater(prev) : indexOrUpdater;
      if (isNaN(next) || next < 0 || next >= songs.length) {
        return 0;
      }
      return next;
    });
  };

  useEffect(() => {
    if (typeof window !== "undefined" && !isNaN(activeSongIndex)) {
      localStorage.setItem("activeSongIndex", String(activeSongIndex));
    }
  }, [activeSongIndex]);

  const [isPlaying, setIsPlaying] = useState(false);
  
  const audioRef = useRef<HTMLAudioElement>(null);
  const playTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const isNative = typeof window !== 'undefined' && Capacitor.isNativePlatform();

  // ---------------------------------------------------------------------
  // Debounced localStorage persistence. JSON.stringify on a 100-item song
  // array is not free, and writing it on every metadata batch makes the JS
  // thread feel "stuck during scanning". Coalesce instead.
  // ---------------------------------------------------------------------
  const persistTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const schedulePersist = useCallback((data: Song[], immediate: boolean) => {
    if (persistTimer.current) clearTimeout(persistTimer.current);
    const run = () => {
      try { localStorage.setItem("scannedSongs", JSON.stringify(data)); }
      catch { /* quota — ignore */ }
      persistTimer.current = null;
    };
    persistTimer.current = setTimeout(run, immediate ? 0 : 1500);
  }, []);

  useEffect(() => {
    if (isNative) {
      try {
        AndroidAudioEngine.addListener('onPlay', () => setIsPlaying(true));
        AndroidAudioEngine.addListener('onPause', () => setIsPlaying(false));
        AndroidAudioEngine.addListener('onNext', () => safeSetActiveSongIndex((prev) => (prev + 1) % songs.length));
        AndroidAudioEngine.addListener('onPrev', () => safeSetActiveSongIndex((prev) => (prev - 1 + songs.length) % songs.length));

        // Progressive metadata enrichment — the native scanner returns the
        // file list instantly, then streams title/artist/album/cover patches
        // back via this event as each file is parsed. Persistence is
        // debounced; we never block the UI thread per batch.
        AndroidAudioEngine.addListener('metadataBatch', (payload: any) => {
          if (!payload?.updates?.length) return;
          setSongs((prev) => {
            const byId = new Map<string, any>();
            for (const u of payload.updates) byId.set(u.id, u);
            let mutated = false;
            const next = prev.map((s) => {
              const patch = byId.get(s.id);
              if (!patch) return s;
              const cover = patch.coverUrl
                ? Capacitor.convertFileSrc(patch.coverUrl)
                : s.coverUrl;
              const updated = {
                ...s,
                title:  patch.title  ?? s.title,
                artist: patch.artist ?? s.artist,
                album:  patch.album  ?? s.album,
                coverUrl: cover,
              };
              if (
                updated.title === s.title &&
                updated.artist === s.artist &&
                updated.album === s.album &&
                updated.coverUrl === s.coverUrl
              ) {
                return s;
              }
              mutated = true;
              return updated;
            });
            if (!mutated) return prev;
            schedulePersist(next, payload.isFinal === true);
            return next;
          });
        });
      } catch (e) {
        console.warn("Failed to subscribe to native audio engine listeners:", e);
      }
    }
    
    return () => {
      if (isNative) {
        try {
          AndroidAudioEngine.removeAllListeners();
        } catch (e) {
          console.warn("Failed to clean up native audio engine listeners:", e);
        }
      }
    };
  }, []);

  // Batch cover art extraction for songs loaded from localStorage without covers
  useEffect(() => {
    if (!isNative || songs.length === 0) return;
    const uncovered = songs.filter(s => !s.coverUrl && s.filePath);
    if (uncovered.length === 0) return;

    let cancelled = false;
    const extractCovers = async () => {
      const BATCH = 3;
      for (let i = 0; i < uncovered.length; i += BATCH) {
        if (cancelled) break;
        const batch = uncovered.slice(i, i + BATCH);
        const results = await Promise.allSettled(
          batch.map(s => AndroidAudioEngine.getCoverArt({ filePath: s.filePath }))
        );
        if (cancelled) break;

        const updates = new Map<string, string>();
        results.forEach((r, idx) => {
          if (r.status === 'fulfilled' && r.value?.coverUrl) {
            updates.set(batch[idx].id, Capacitor.convertFileSrc(r.value.coverUrl));
          }
        });

        if (updates.size > 0) {
          setSongs(prev => {
            const next = prev.map(s => updates.has(s.id) ? { ...s, coverUrl: updates.get(s.id)! } : s);
            schedulePersist(next, false);
            return next;
          });
        }
        // Small delay between batches to keep UI responsive
        await new Promise(r => setTimeout(r, 50));
      }
    };
    extractCovers();
    return () => { cancelled = true; };
  }, [isNative, songs.length]);

  useEffect(() => {
    if (audioRef.current && !isNaN(activeSongIndex)) {
      if (isPlaying) {
        audioRef.current.play().catch(e => console.error("Playback failed:", e));
      } else {
        audioRef.current.pause();
      }
    }
  }, [isPlaying, activeSongIndex]);

  // -------------------------------------------------------------------------
  // Native playback bridge
  //
  // Whenever the user picks a song, hand the SAF URI to the Android plugin.
  // The plugin owns MediaExtractor / MediaCodec / AudioTrack — we just tell
  // it which file to play and whether to be playing or paused.
  // -------------------------------------------------------------------------
  const lastPlayedUriRef = useRef<string | null>(null);

  useEffect(() => {
    if (!isNative) return;
    const song = songs[activeSongIndex];
    if (!song?.filePath) return;

    // Switching to a different track — ask the engine to load it.
    if (lastPlayedUriRef.current !== song.filePath) {
      lastPlayedUriRef.current = song.filePath;
      if (isPlaying) {
        if (playTimerRef.current) clearTimeout(playTimerRef.current);
        if (typeof document !== 'undefined' && document.visibilityState === 'hidden') {
          // Background: bypass setTimeout completely to avoid WebView timer clamping
          AndroidAudioEngine.play({ uri: song.filePath })
            .catch((e: any) => console.error("Native play failed:", e));
        } else {
          // Foreground: imperceptible 50ms debounce to coalesce rapid swipes
          playTimerRef.current = setTimeout(() => {
            AndroidAudioEngine.play({ uri: song.filePath })
              .catch((e: any) => console.error("Native play failed:", e));
          }, 50);
        }
      }
      return;
    }

    // Same track — just toggle play/pause on the running pipeline.
    if (isPlaying) {
      AndroidAudioEngine.resumePlayback()
        .catch(() => AndroidAudioEngine.play({ uri: song.filePath })
          .catch((e: any) => console.error("Native resume failed:", e)));
    } else {
      AndroidAudioEngine.pausePlayback()
        .catch((e: any) => console.warn("Native pause failed:", e));
    }
  }, [isPlaying, activeSongIndex, songs, isNative]);

  // Pick a directory and scan audio files from it
  const handleScanFiles = useCallback(async () => {
    if (!isNative) {
      console.log("File scanning only available on native platform");
      return;
    }

    setIsScanning(true);
    try {
      const result: any = await AndroidAudioEngine.pickDirectoryAndScan();
      if (result?.files?.length) {
        const scannedSongs: Song[] = result.files.map((file: any, index: number) => ({
          id: file.id || String(index),
          title: file.title || 'Unknown Title',
          artist: file.artist || 'Unknown Artist',
          album: file.album || undefined,
          duration: file.duration || 0,
          filePath: file.filePath || '',
          // Native plugin writes embedded album art to <cache>/artwork/.
          coverUrl: file.coverUrl
            ? Capacitor.convertFileSrc(file.coverUrl)
            : '',
        }));
        setSongs(scannedSongs);
        setActiveSongIndex(0);
        // Persist debounced — metadataBatch events will replace this anyway,
        // and we don't want to block the JS thread on a giant write.
        schedulePersist(scannedSongs, false);
        if (result.directoryUri) {
          localStorage.setItem("lastDirectoryUri", result.directoryUri);
        }
      }
    } catch (e) {
      // pickDirectoryAndScan rejects when the user cancels the picker.
      // Don't surface that as an error — just clear the spinner.
      console.warn("Scan failed or cancelled:", e);
    } finally {
      setIsScanning(false);
    }
  }, [isNative]);

  // Load previously scanned songs on mount
  useEffect(() => {
    if (isNative) {
      const saved = localStorage.getItem("scannedSongs");
      if (saved) {
        try {
          const parsed = JSON.parse(saved);
          if (Array.isArray(parsed) && parsed.length > 0) {
            setSongs(parsed);
          }
        } catch (e) {
          // ignore parse errors
        }
      }
    }
  }, [isNative]);

  const activeSong = songs[activeSongIndex] || songs[0] || null;
  const hasSongs = songs.length > 0;

  return (
    <div className={isNative ? "h-screen w-screen bg-[#F0F3F8] font-sans overflow-hidden" : "min-h-screen bg-[#E0E5EC] flex flex-col items-center justify-center p-4 font-sans sm:p-8"}>
      {/* Hidden web-only audio fallback. On native the AndroidAudioEngine
          plugin owns playback end-to-end via MediaCodec + AudioTrack. */}
      {!isNative && (
        <audio ref={audioRef} loop />
      )}

      {/* Mobile Frame Simulation or Native Fullscreen */}
      <div className={isNative ? "w-full h-full bg-[#F0F3F8] overflow-hidden relative" : "w-full max-w-[390px] h-[844px] bg-[#F0F3F8] rounded-[55px] shadow-[20px_20px_60px_#bec3ca,-20px_-20px_60px_#ffffff] overflow-hidden relative border-[12px] border-[#F0F3F8]/50"}>
      
        <ExploreScreen 
          songs={songs} 
          activeIndex={activeSongIndex} 
          onSelect={(index) => safeSetActiveSongIndex(index)}
          onPlay={() => {
            setIsPlaying(true);
            setCurrentView('player');
          }}
          onOpenPlayer={() => setCurrentView('player')}
          onScanFiles={handleScanFiles}
          isPlaying={isPlaying}
          isScanning={isScanning}
        />

        <AnimatePresence mode="wait">
          {currentView === 'player' && hasSongs && activeSong && (
            <motion.div 
              initial={{ y: "100%", opacity: 0.8 }}
              animate={{ y: 0, opacity: 1 }}
              exit={{ y: "100%", opacity: 0.8 }}
              transition={{ 
                type: "tween",
                duration: 0.35,
                ease: [0.32, 0.72, 0, 1],
              }}
              className="absolute inset-0 z-50 bg-[#F0F3F8]"
              style={{ willChange: "transform, opacity" }}
            >
              <PlayerScreen 
                song={activeSong}
                songs={songs}
                activeIndex={activeSongIndex}
                onSelect={(idx) => safeSetActiveSongIndex(idx)}
                isPlaying={isPlaying}
                onTogglePlay={() => setIsPlaying(!isPlaying)}
                onBack={() => setCurrentView('explore')}
                onNext={() => safeSetActiveSongIndex((prev) => (prev + 1) % songs.length)}
                onPrev={() => safeSetActiveSongIndex((prev) => (prev - 1 + songs.length) % songs.length)}
              />
            </motion.div>
          )}
        </AnimatePresence>

      </div>
    </div>
  );
}
