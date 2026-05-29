export interface Song {
  id: string;
  title: string;
  artist: string;
  coverUrl: string;
  album?: string;
  year?: string;
  duration?: number;
  filePath?: string;
}
