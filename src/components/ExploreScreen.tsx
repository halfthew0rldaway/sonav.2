import { useState, useCallback, useRef } from "react";
import { MoreHorizontal, FolderOpen, Disc } from "lucide-react";
import { Song } from "../types";

interface Props {
  songs: Song[];
  activeIndex: number;
  onSelect: (index: number) => void;
  onPlay: () => void;
  onOpenPlayer: () => void;
  onScanFiles: () => void;
  isPlaying: boolean;
  isScanning?: boolean;
}

export function ExploreScreen({
  songs,
  activeIndex,
  onSelect,
  onPlay,
  onOpenPlayer,
  onScanFiles,
  isPlaying,
  isScanning = false,
}: Props) {
  // Touch/swipe handling — no framer-motion drag, pure pointer events
  const startY = useRef(0);
  const isDragging = useRef(false);

  const handlePointerDown = useCallback((e: React.PointerEvent) => {
    startY.current = e.clientY;
    isDragging.current = true;
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
  }, []);

  const handlePointerUp = useCallback(
    (e: React.PointerEvent) => {
      if (!isDragging.current) return;
      isDragging.current = false;
      const dy = e.clientY - startY.current;
      if (dy < -30) {
        onSelect((activeIndex + 1) % songs.length);
      } else if (dy > 30) {
        onSelect((activeIndex - 1 + songs.length) % songs.length);
      }
    },
    [activeIndex, songs.length, onSelect]
  );

  return (
    <div className="h-full flex flex-col relative w-full bg-[#F0F3F8] overflow-hidden">
      {/* Header */}
      <div className="flex items-center justify-between px-8 pt-12 pb-6 z-20 relative">
        <h1 className="text-3xl font-bold text-gray-800 tracking-tight">
          Explore
        </h1>
        <div className="flex items-center gap-2">
          <button
            onClick={onScanFiles}
            disabled={isScanning}
            className="p-2.5 text-gray-600 rounded-full bg-[#F0F3F8] shadow-[4px_4px_8px_#d9dde6,-4px_-4px_8px_#ffffff] active:shadow-[inset_2px_2px_4px_#d9dde6,inset_-2px_-2px_4px_#ffffff] transition-shadow disabled:opacity-50"
          >
            <FolderOpen size={20} className={isScanning ? "animate-pulse" : ""} />
          </button>
          <button className="p-2 text-gray-500 rounded-full active:bg-black/5 transition-colors">
            <MoreHorizontal size={24} />
          </button>
        </div>
      </div>

      {/* Song Count Badge */}
      {songs.length > 0 && (
        <div className="px-8 pb-4 z-20 relative">
          <span className="text-xs font-medium text-gray-400 tracking-wide uppercase">
            {songs.length} {songs.length === 1 ? "track" : "tracks"}
          </span>
        </div>
      )}

      {/* Empty state */}
      {songs.length === 0 && (
        <div className="flex-1 flex flex-col items-center justify-center px-10 text-center select-none z-10">
          <div className="w-24 h-24 rounded-[28px] bg-[#F0F3F8] shadow-[10px_10px_20px_#d9dde6,-10px_-10px_20px_#ffffff] flex items-center justify-center mb-6">
            <FolderOpen size={36} className="text-gray-500" />
          </div>
          <h2 className="text-xl font-bold text-gray-800 tracking-tight">
            Your library is empty
          </h2>
          <p className="text-sm text-gray-500 mt-2 leading-relaxed max-w-[260px]">
            Pick a folder to scan for FLAC, MP3, DSD and other audio files on this device.
          </p>
          <button
            onClick={onScanFiles}
            disabled={isScanning}
            className="mt-6 px-6 py-3 rounded-full bg-[#F0F3F8] shadow-[6px_6px_12px_#d9dde6,-6px_-6px_12px_#ffffff] active:shadow-[inset_3px_3px_6px_#d9dde6,inset_-3px_-3px_6px_#ffffff] text-sm font-bold text-gray-700 tracking-wide flex items-center gap-2 disabled:opacity-50"
          >
            <FolderOpen size={16} className={isScanning ? "animate-pulse" : ""} />
            {isScanning ? "Scanning…" : "Choose folder"}
          </button>
        </div>
      )}

      {/* Card Stack — pure CSS transforms, no framer-motion */}
      {songs.length > 0 && (
        <div
          className="flex-1 px-4 pb-32 relative flex flex-col justify-center select-none touch-none z-10 w-full h-full"
          onPointerDown={handlePointerDown}
          onPointerUp={handlePointerUp}
          onPointerCancel={() => { isDragging.current = false; }}
        >
          <div className="absolute inset-x-0 inset-y-12 flex flex-col items-center justify-center px-4">
            {songs.map((song, idx) => {
              const N = songs.length;
              let distance = idx - activeIndex;
              if (distance > N / 2) distance -= N;
              else if (distance < -N / 2) distance += N;

              const isActive = idx === activeIndex;
              const absDistance = Math.abs(distance);

              if (absDistance > 4) return null;

              const translateY = distance * 88;
              const translateX = isActive ? 0 : absDistance * 18;
              const rotateZ = isActive ? 0 : distance * -5;
              const scale = isActive ? 1.02 : Math.max(0.92 - absDistance * 0.03, 0.8);
              const opacity = Math.max(1 - absDistance * 0.25, 0);

              return (
                <div
                  key={song.id}
                  onClick={() => onSelect(idx)}
                  className={`absolute w-full flex items-center p-3 rounded-[32px] cursor-pointer ${
                    isActive
                      ? "bg-[#F0F3F8] shadow-[10px_10px_20px_#d9dde6,-10px_-10px_20px_#ffffff]"
                      : ""
                  }`}
                  style={{
                    transform: `translate3d(${translateX}px, ${translateY}px, 0) rotate(${rotateZ}deg) scale(${scale})`,
                    opacity,
                    zIndex: 20 - absDistance,
                    transition: 'transform 0.35s cubic-bezier(0.22, 1, 0.36, 1), opacity 0.3s ease-out',
                    willChange: 'transform',
                    backfaceVisibility: 'hidden',
                  }}
                >
                  <div className={`w-20 h-20 rounded-full overflow-hidden flex-shrink-0 ${isActive ? "shadow-md" : ""}`}>
                    <div 
                      className={`w-full h-full relative rounded-full p-[2px] bg-gradient-to-br from-gray-200 to-gray-400 ${isActive && isPlaying ? "animate-spin" : ""}`}
                      style={{ animationDuration: "4s", animationTimingFunction: "linear" }}
                    >
                      {song.coverUrl ? (
                        <img
                          src={song.coverUrl}
                          alt={song.title}
                          className="w-full h-full object-cover rounded-full pointer-events-none"
                          loading="lazy"
                        />
                      ) : (
                        <div className="w-full h-full rounded-full bg-gradient-to-br from-gray-300 to-gray-500 flex items-center justify-center">
                          <Disc size={32} className="text-white/70" />
                        </div>
                      )}
                      <div className="absolute inset-0 m-auto w-3 h-3 bg-[#F0F3F8] rounded-full shadow-inner" />
                      <div className="absolute inset-0 rounded-full border-[1px] border-white/20 m-1" />
                    </div>
                  </div>

                  <div className="ml-5 flex-1 p-2 pointer-events-none min-w-0">
                    <h3 className={`font-bold text-lg leading-tight truncate ${isActive ? "text-gray-900" : "text-gray-500"}`}>
                      {song.title}
                    </h3>
                    <p className={`text-sm mt-1 truncate ${isActive ? "text-gray-500" : "text-gray-400"}`}>
                      {song.artist}
                    </p>
                    {song.album && isActive && (
                      <p className="text-xs mt-0.5 text-gray-400 truncate">{song.album}</p>
                    )}
                  </div>

                  {isActive && (
                    <button
                      onClick={(e) => {
                        e.stopPropagation();
                        onPlay();
                      }}
                      className="mr-3 w-14 h-14 rounded-full bg-[#F0F3F8] shadow-[5px_5px_10px_#d9dde6,-5px_-5px_10px_#ffffff] flex items-center justify-center text-gray-700 active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] transition-shadow"
                    >
                      <span className="font-semibold text-sm">Play</span>
                    </button>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      )}

      {/* Bottom Floating Play Button */}
      {isPlaying && (
        <div className="absolute bottom-8 right-8 z-30 flex items-center justify-center">
          <button
            onClick={onOpenPlayer}
            className="p-4 text-gray-800 rounded-full shadow-[8px_8px_16px_#d9dde6,-8px_-8px_16px_#ffffff] bg-[#F0F3F8] w-16 h-16 flex items-center justify-center active:shadow-[inset_2px_2px_5px_#d9dde6,inset_-2px_-2px_5px_#ffffff] transition-shadow"
          >
            <Disc
              size={34}
              className="animate-spin"
              style={{ animationDuration: "4s" }}
            />
          </button>
        </div>
      )}
    </div>
  );
}
