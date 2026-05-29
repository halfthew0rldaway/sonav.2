import { Song } from './types';

/**
 * The explorer is intentionally empty until the user picks a directory
 * via the folder button. Real entries are scanned natively (FLAC / MP3 /
 * DSD / WAV / etc.) and pushed into state from App.tsx.
 */
export const songs: Song[] = [];
