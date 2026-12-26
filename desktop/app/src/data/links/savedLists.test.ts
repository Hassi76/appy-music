// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Track } from '@/data/music/types';

const searchSongs = vi.hoisted(() => vi.fn());
const read = vi.hoisted(() => vi.fn());
vi.mock('@/data/music/api', () => ({ searchSongs }));
vi.mock('@/data/spotify/api', () => ({
  candidateOf: (t: Track) => ({ title: t.title, artist: t.artists.map((a) => a.name).join(', '), durationSec: t.durationSec, album: null, explicit: false }),
}));
vi.mock('@/desktop', () => ({ desktop: { links: { read } } }));

import { matchList, openLink, pick, remove, useSavedLists } from './savedLists';

const song = (videoId: string, title: string, artist: string, durationSec: number | null = 200): Track => ({ videoId, title, artists: [{ name: artist, id: null }], album: null, durationSec, explicit: false, thumbnail: null, index: null, plays: null });
const linked = (title: string, artist: string) => ({ title, artist, durationMs: 200_000, imageUrl: null });
const settled = () => vi.waitFor(() => expect(useSavedLists.getState().lists[0]?.rows.some((r) => r.unavailable === 'matching')).toBe(false));

beforeEach(() => {
  localStorage.clear();
  useSavedLists.setState({ lists: [], refused: false });
  searchSongs.mockReset();
  read.mockReset();
});

describe('playlists from a link', () => {
  it('never lets a stranger’s song in', () => {
    expect(pick(song('', 'Blinding Lights', 'The Weeknd'), [song('no', 'Something Else', 'Somebody')])).toBeNull();
    expect(pick(song('', 'Blinding Lights', 'The Weeknd', null), [song('yes', 'Blinding Lights', 'The Weeknd')])?.videoId).toBe('yes');
  });
  it('matches in order, names what is missing, and is still there after a restart', async () => {
    read.mockResolvedValue({ service: 'Amazon Music', name: 'Mine', cutShort: false, youtubeId: null, tracks: [linked('One', 'A'), linked('Two', 'B')] });
    searchSongs.mockImplementation(async (query: string) => (query.startsWith('One') ? [song('v1', 'One', 'A')] : []));
    const path = await openLink('link');
    await settled();
    const [list] = useSavedLists.getState().lists;
    expect(path).toBe(`/import/${list!.id}`);
    expect(list!.rows.map((r) => [r.videoId.slice(0, 4), r.unavailable])).toEqual([['v1', undefined], ['link', 'missing']]);
    await vi.waitFor(() => expect(JSON.parse(localStorage.getItem('appy:linked-playlists')!)[0].rows[0].videoId).toBe('v1'));
    remove(list!.id);
    expect(localStorage.getItem('appy:linked-playlists')).toBe('[]');
  });
  it('opens a YouTube playlist as it is, and passes on what went wrong', async () => {
    read.mockResolvedValueOnce({ service: 'YouTube', name: '', tracks: [], cutShort: false, youtubeId: 'PL1' });
    expect(await openLink('x')).toBe('/playlist/VLPL1');
    read.mockResolvedValueOnce({ error: 'That playlist is private, or the link is wrong' });
    await expect(openLink('x')).rejects.toThrow('private');
  });
  it('leaves a song waiting when the search itself failed', async () => {
    vi.useFakeTimers();
    searchSongs.mockRejectedValue(new Error('429'));
    useSavedLists.setState({ lists: [{ id: 'a', service: 'Deezer', name: 'x', cutShort: false, rows: [{ ...song('link:a:0', 'One', 'A'), unavailable: 'matching' }] }] });
    const done = matchList('a');
    await vi.advanceTimersByTimeAsync(13_000);
    await done;
    vi.useRealTimers();
    expect(searchSongs).toHaveBeenCalledTimes(4);
    expect(useSavedLists.getState().lists[0]!.rows[0]!.unavailable).toBe('matching');
  });
});
