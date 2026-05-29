/**
 * Lyrics service using lrclib.net API — same source as uapp_wannabe.
 */

export interface LyricsLine {
  timeMs: number;
  text: string;
}

export interface LyricsData {
  plain: string | null;
  synced: LyricsLine[] | null;
}

interface LrcResponse {
  plainLyrics: string | null;
  syncedLyrics: string | null;
}

function parseLrc(lrc: string): LyricsLine[] {
  const lines: LyricsLine[] = [];
  const regex = /\[(\d+):(\d+)[.:](\d+)\](.*)/;

  for (const line of lrc.split('\n')) {
    const match = regex.exec(line);
    if (match) {
      const min = parseInt(match[1], 10);
      const sec = parseInt(match[2], 10);
      let msStr = match[3];
      if (msStr.length === 2) msStr += '0';
      const ms = parseInt(msStr, 10);
      const time = min * 60000 + sec * 1000 + ms;
      const text = match[4].trim();
      if (text) {
        lines.push({ timeMs: time, text });
      }
    }
  }

  return lines.sort((a, b) => a.timeMs - b.timeMs);
}

export async function fetchLyrics(
  artist: string,
  title: string,
  durationMs: number
): Promise<LyricsData> {
  try {
    const params = new URLSearchParams({
      artist_name: artist,
      track_name: title,
      duration: Math.round(durationMs / 1000).toString(),
    });

    const response = await fetch(`https://lrclib.net/api/get?${params}`, {
      headers: {
        'User-Agent': 'SonaMusicPlayer (https://github.com/halfthew0rldaway/Sona)',
      },
    });

    if (!response.ok) return { plain: null, synced: null };

    const data: LrcResponse = await response.json();
    const synced = data.syncedLyrics ? parseLrc(data.syncedLyrics) : null;

    return { plain: data.plainLyrics, synced };
  } catch {
    return { plain: null, synced: null };
  }
}
