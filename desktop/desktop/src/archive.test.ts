import { describe, expect, it } from 'vitest';
import { ARCHIVE_HOST, archiveAnswer, seconds } from './archive';

const at = (path: string) => new URL(`https://${ARCHIVE_HOST}${path}`);
const show = { metadata: { title: 'Live 2005', creator: ['Jack Johnson'] }, files: [
  { name: '01 Intro.flac', length: '23.4' }, { name: 'd1/02 #1.flac', title: 'Banana Pancakes', length: '3:45' }, { name: '02.mp3' }, { name: 'x.flac', private: 'true' }] };
const read = async (url: string) => (url.includes('advancedsearch') ? { response: { docs: [{ identifier: 'jj' }, { identifier: 'gone' }] } } : url.endsWith('/jj') ? show : Promise.reject(new Error('gone')));

describe('the built-in Internet Archive addon', () => {
  it('puts the song asked for first and leaves out what is private or lossy', async () => {
    const { tracks } = (await archiveAnswer(at('/search?q=Jack+Johnson+banana'), read)).body as { tracks: { title: string; id: string; duration: number; artist: string }[] };
    expect(tracks.map((t) => t.title)).toEqual(['Banana Pancakes', 'Intro']);
    expect(tracks[0]).toMatchObject({ id: 'jj/d1/02 #1.flac', duration: 225, artist: 'Jack Johnson' });
  });
  it('never offers a concert in place of a record', async () => {
    expect((await archiveAnswer(at('/search?q=x&title=x&artist=y'), read)).body).toEqual({ tracks: [] });
  });
  it('streams from the archive with every part of the name escaped', async () => {
    expect((await archiveAnswer(at(`/stream/${encodeURIComponent('jj/d1/02 #1.flac')}`), read)).body).toMatchObject({ url: 'https://archive.org/download/jj/d1/02%20%231.flac', codec: 'flac' });
  });
  it('reads lengths in either shape', () => expect([seconds('1:02:03'), seconds('225.4'), seconds(undefined)]).toEqual([3723, 225.4, null]));
});
