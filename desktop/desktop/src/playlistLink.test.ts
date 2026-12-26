import { describe, expect, it } from 'vitest';
import { amazon, apple, deezerPage, linkIn, place, plain, readPlaylistLink, saavnTracks, spotifyEmbed, spotifyPage, type Answer, type Ask } from './playlistLink';

const ok = (body: string): Answer => ({ status: 200, location: null, body });
const ID = '37i9dQZF1DXcBWIGoYBM5M';
const embed = (tracks: { title: string; subtitle: string; duration: number }[], accessToken = 'pass') =>
  `<script id="__NEXT_DATA__" type="application/json">${JSON.stringify({ props: { pageProps: { state: { data: { entity: { name: 'Hits', trackList: tracks } }, settings: { session: { accessToken } } } } } })}</script>`;

describe('links', () => {
  it('finds the link among the words an app shares it with', () => {
    expect(linkIn(`Listen to this: https://open.spotify.com/playlist/${ID}?si=1.`)).toBe(`https://open.spotify.com/playlist/${ID}?si=1`);
    expect(linkIn('music.youtube.com/playlist?list=PL1')).toBe('https://music.youtube.com/playlist?list=PL1');
    expect(linkIn('hello')).toBeNull();
  });
  it('knows every service, and nothing that only looks like one', () => {
    expect(place(`https://open.spotify.com/intl-de/album/${ID}`)).toMatchObject({ service: 'Spotify', id: ID, album: true });
    expect(place('https://music.apple.com/in/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb')).toMatchObject({ service: 'Apple Music', album: false });
    expect(place('https://music.amazon.in/user-playlists/a322b42ca2d04f40b5cab88dec96bcb7sune?ref=x')?.url).toBe('https://music.amazon.in/embed/a322b42ca2d04f40b5cab88dec96bcb7sune');
    expect(place('https://www.deezer.com/en/playlist/3155776842')).toMatchObject({ service: 'Deezer', id: '3155776842' });
    expect(place('https://www.jiosaavn.com/featured/trending-today/I3kvhipIy73uCJW60TJk1Q__')).toMatchObject({ service: 'JioSaavn', id: 'I3kvhipIy73uCJW60TJk1Q__' });
    expect(place('https://youtu.be/abc?list=PLx_1-2')).toMatchObject({ service: 'YouTube', id: 'PLx_1-2' });
    for (const no of [`https://spotify.com.evil.com/playlist/${ID}`, 'https://music.amazon.evil.com/playlists/B07QH6QP6Z', 'https://open.spotify.com/track/abc', `file:///playlist/${ID}`]) expect(place(no)).toBeNull();
  });
});

describe('reading', () => {
  it('reads each service’s own page', () => {
    expect(spotifyEmbed(embed([{ title: 'One', subtitle: 'A,\u00a0B', duration: 1000 }]))).toMatchObject({ name: 'Hits', token: 'pass', tracks: [{ title: 'One', artist: 'A, B', durationMs: 1000 }] });
    const song = { title: 'One', artistName: 'A', duration: 5 };
    expect(apple(`<meta property="og:title" content="Mix &amp; Match on Apple Music"><script id="serialized-server-data">${JSON.stringify([{ items: [song, song] }])}</script>`)).toEqual({ name: 'Mix & Match', tracks: [{ title: 'One', artist: 'A', durationMs: 5, imageUrl: null }] });
    expect(amazon('<p id="contentTitle">Mine</p> 3 songs <ul id="tracksContainer"><li class="trackItem"><p class="trackListTitle"><a href="#">One &amp; Only [Explicit]</a></p><p class="trackListArtist">A</p></li>')).toEqual({ name: 'Mine', cutShort: true, tracks: [{ title: 'One & Only', artist: 'A', durationMs: 0, imageUrl: null }] });
    expect(deezerPage({ data: [{ title: 'One', duration: 3, artist: { name: 'A' } }] })[0]).toMatchObject({ artist: 'A', durationMs: 3000 });
    expect(saavnTracks([{ type: 'song', title: 'Tum &quot;Hi&quot;', more_info: { duration: '261', artistMap: { primary_artists: [{ name: 'Arijit' }] } } }, { type: 'album', title: 'No' }])).toEqual([{ title: 'Tum "Hi"', artist: 'Arijit', durationMs: 261000, imageUrl: null }]);
    expect(plain('&#39;&#x41;')).toBe("'A");
  });
  it('gets a long Spotify list to the end, and says when it could not', async () => {
    const hundred = Array.from({ length: 100 }, (_, i) => ({ title: `S${i}`, subtitle: 'A', duration: 1 }));
    const page = { data: { playlistV2: { content: { totalCount: 101, items: [{ itemV2: { data: { name: 'Last', artists: { items: [{ profile: { name: 'Z' } }] }, trackDuration: { totalMilliseconds: 9 } } } }] } } } };
    expect(spotifyPage(page.data.playlistV2.content).seen).toBe(1);
    const ask: Ask = async (url, headers) => (url.includes('/embed/') ? ok(embed(hundred)) : headers?.Authorization === 'Bearer pass' ? ok(JSON.stringify(page)) : { status: 401, location: null, body: '' });
    expect(await readPlaylistLink(`spotify:playlist:${ID}`, ask)).toMatchObject({ cutShort: false, tracks: { length: 101 } });
    expect(await readPlaylistLink(`spotify:playlist:${ID}`, async (url) => (url.includes('/embed/') ? ok(embed(hundred)) : { status: 500, location: null, body: '' }))).toMatchObject({ cutShort: true, tracks: { length: 100 } });
  });
  it('follows a short link to its service and nowhere else', async () => {
    const asked: string[] = [];
    const ask = (to: string): Ask => async (url) => (asked.push(url), url.includes('/embed/') ? ok(embed([{ title: 'One', subtitle: 'A', duration: 1 }])) : { status: 302, location: to, body: '' });
    expect((await readPlaylistLink('https://spotify.link/abc', ask(`https://open.spotify.com/playlist/${ID}`))).name).toBe('Hits');
    asked.length = 0;
    await expect(readPlaylistLink('https://spotify.link/abc', ask('https://evil.com/x'))).rejects.toThrow('not a playlist');
    expect(asked).toEqual(['https://spotify.link/abc']);
  });
  it('says what is wrong in words', async () => {
    await expect(readPlaylistLink('', async () => ok(''))).rejects.toThrow('Paste a playlist link first');
    await expect(readPlaylistLink(`https://open.spotify.com/playlist/${ID}`, async () => ({ status: 404, location: null, body: '' }))).rejects.toThrow('private');
  });
});
