import { create } from 'zustand';
import { best, isSevereMismatch, sharesArtist } from '@/data/match/trackMatcher';
import { searchSongs } from '@/data/music/api';
import type { Track } from '@/data/music/types';
import { candidateOf } from '@/data/spotify/api';
import { desktop, type LinkedList, type LinkedTrack } from '@/desktop';

/**
 * Playlists brought in with a link (Android's online/PlaylistLink.kt and
 * ui/LinkPage.kt): read by the desktop app, each song looked up on YouTube
 * Music, and kept on this computer. No account is needed for any of it.
 */
export interface SavedList {
  id: string;
  service: string;
  name: string;
  /** The service only showed its beginning. */
  cutShort: boolean;
  rows: Track[];
}

const KEY = 'appy:linked-playlists';
const AT_ONCE = 4;
const WAITS = [1_000, 3_000, 8_000];

function load(): SavedList[] {
  try {
    const saved = JSON.parse(localStorage.getItem(KEY) ?? '[]') as unknown;
    return Array.isArray(saved) ? (saved as SavedList[]).filter((list) => list && typeof list.id === 'string' && Array.isArray(list.rows)) : [];
  } catch {
    return [];
  }
}

interface SavedLists {
  lists: SavedList[];
  /** YouTube has been turning searches down, as it does after a few hundred. */
  refused: boolean;
}

export const useSavedLists = create<SavedLists>()(() => ({ lists: load(), refused: false }));

/** False when this computer had no room left for it. */
function save(): boolean {
  try {
    localStorage.setItem(KEY, JSON.stringify(useSavedLists.getState().lists));
    return true;
  } catch {
    return false;
  }
}

const update = (id: string, change: (list: SavedList) => SavedList) =>
  useSavedLists.setState((state) => ({ lists: state.lists.map((list) => (list.id === id ? change(list) : list)) }));

const row = (track: LinkedTrack, id: string, unavailable?: Track['unavailable']): Track => ({
  videoId: id,
  title: track.title,
  artists: track.artist ? track.artist.split(', ').map((name) => ({ name, id: null })) : [],
  album: null,
  durationSec: track.durationMs > 0 ? Math.round(track.durationMs / 1000) : null,
  explicit: false,
  thumbnail: track.imageUrl,
  index: null,
  plays: null,
  unavailable,
});

/**
 * The song among [hits] that is [wanted]: BitChord's matcher, and failing that
 * the first hit, which has to share the artist so a stranger's song never gets in.
 */
export function pick(wanted: Track, hits: Track[]): Track | null {
  const artist = wanted.artists.map((a) => a.name).join(', ');
  const found = best(hits.map((track) => ({ ...candidateOf(track), track })), { title: wanted.title, artist, durationSec: wanted.durationSec, album: null });
  if (found) return found.track;
  const first = hits[0];
  return first && sharesArtist(artist, candidateOf(first).artist) && !isSevereMismatch(wanted.durationSec, first.durationSec) ? first : null;
}

const running = new Set<string>();
const pause = (ms: number) => new Promise((done) => setTimeout(done, ms));

async function look(wanted: Track): Promise<Track | null | 'failed'> {
  const query = [wanted.title, ...wanted.artists.map((a) => a.name)].join(' ');
  for (const wait of [...WAITS, null]) {
    try {
      const found = pick(wanted, await searchSongs(query));
      useSavedLists.setState({ refused: false });
      return found;
    } catch {
      if (wait === null) break;
      if (wait === WAITS.at(-1)) useSavedLists.setState({ refused: true });
      await pause(wait);
    }
  }
  return 'failed';
}

/** Looks up the songs of [id] that are still waiting, four at a time and in order. A search that fails leaves its song waiting. */
export async function matchList(id: string): Promise<void> {
  if (running.has(id)) return;
  running.add(id);
  const list = () => useSavedLists.getState().lists.find((one) => one.id === id);
  const waiting = (list()?.rows ?? []).flatMap((track, i) => (track.unavailable === 'matching' ? [{ track, i }] : []));
  let next = 0;
  let failed = 0;
  const worker = async () => {
    while (next < waiting.length && list() && failed < 12) {
      const { track, i } = waiting[next++]!;
      const found = await look(track);
      if (found === 'failed') {
        failed++;
        continue;
      }
      update(id, (now) => ({ ...now, rows: now.rows.map((old, at) => (at !== i ? old : found ? { ...found, thumbnail: found.thumbnail ?? track.thumbnail } : { ...track, unavailable: 'missing' })) }));
      if (next % 20 === 0) save();
    }
  };
  try {
    await Promise.all(Array.from({ length: AT_ONCE }, worker));
  } finally {
    running.delete(id);
    useSavedLists.setState({ refused: false });
    save();
  }
}

export const canReadLinks = !!desktop?.links;

/** Reads what [text] links to: a list saved here, or the page of a YouTube playlist, which opens as it is. */
export async function openLink(text: string): Promise<string> {
  if (!desktop?.links) throw new Error('Playlist links open in the Appy Music app for Windows, Mac and Linux.');
  const answer = await desktop.links.read(text);
  if ('error' in answer) throw new Error(answer.error);
  if (answer.youtubeId) return `/playlist/${encodeURIComponent(`VL${answer.youtubeId}`)}`;
  return `/import/${keep(answer)}`;
}

function keep(read: LinkedList): string {
  const id = crypto.randomUUID();
  const list: SavedList = { id, service: read.service, name: read.name, cutShort: read.cutShort, rows: read.tracks.map((track, i) => row(track, `link:${id}:${i}`, 'matching')) };
  useSavedLists.setState((state) => ({ lists: [list, ...state.lists] }));
  if (!save()) {
    remove(id);
    throw new Error('There is no room left for another playlist. Remove one that came from a link first.');
  }
  void matchList(id);
  return id;
}

export function remove(id: string): void {
  useSavedLists.setState((state) => ({ lists: state.lists.filter((list) => list.id !== id) }));
  save();
}
