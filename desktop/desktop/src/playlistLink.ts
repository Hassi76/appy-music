/**
 * Reads a public playlist or album from the link anyone can share, without an
 * account: Spotify, Apple Music, Amazon Music, JioSaavn and Deezer. A YouTube
 * link only gives its id, for the app opens those lists itself. The same reader
 * as Android's online/PlaylistLink.kt; the Spotify part is after BitChord's
 * SpotifyImporter (GPL-3.0-or-later). Runs in the app, since those pages don't
 * answer other sites' pages.
 */
export type LinkService = 'Spotify' | 'Apple Music' | 'Amazon Music' | 'JioSaavn' | 'Deezer' | 'YouTube';

export interface LinkedTrack {
  title: string;
  artist: string;
  durationMs: number;
  imageUrl: string | null;
}

export interface LinkedList {
  service: LinkService;
  name: string;
  tracks: LinkedTrack[];
  /** The service only showed the beginning. */
  cutShort: boolean;
  /** A YouTube list's id: nothing has to be matched. */
  youtubeId: string | null;
}

export interface Place {
  service: LinkService;
  id: string;
  album: boolean;
  url: string;
}

/** What asking for a page gives. [location] is set when it leads elsewhere, which is never followed unseen. */
export interface Answer {
  status: number;
  location: string | null;
  body: string;
}
export type Ask = (url: string, headers?: Record<string, string>) => Promise<Answer>;

/** Something to tell the listener, in words. */
export class LinkError extends Error {}

const PAGE = 100;
const MOST = 10_000;
const PLAYLIST_QUERY = '19ff1327c29e99c208c86d7a9d8f1929cfdf3d3202a0ff4253c821f1901aa94d';
const SAAVN = 'https://www.jiosaavn.com/api.php?_format=json&_marker=0&api_version=4&ctx=web6dot0';
const AMAZON = /^music\.amazon\.(?:com|in|ca|de|fr|it|es|co\.uk|co\.jp|com\.br|com\.mx|com\.au)$/;
const SHORT = ['spotify.link', 'spoti.fi', 'link.deezer.com', 'deezer.page.link'];
const PRIVATE = 'That playlist is private, or the link is wrong';
const UNREADABLE = 'That is not a playlist this can read. Use a Spotify, Apple Music, Amazon Music, YouTube, JioSaavn or Deezer playlist link.';

// ---- Links ----

/** The first link in [text]: apps share theirs with words around it. */
export function linkIn(text: string): string | null {
  return (
    /spotify:(?:playlist|album):[A-Za-z0-9]{22}/.exec(text)?.[0] ??
    /https?:\/\/[^\s"<>]+/i.exec(text)?.[0].replace(/[.,)]+$/, '') ??
    (/(?:[a-z0-9-]+\.)+(?:com|link|fi|be)\/[^\s"<>]+/i.exec(text)?.[0].replace(/^/, 'https://') || null)
  );
}

function parse(link: string): URL | null {
  try {
    const url = new URL(link);
    return url.protocol === 'https:' || url.protocol === 'http:' ? url : null;
  } catch {
    return null;
  }
}

const isAt = (url: URL, domain: string) => url.hostname === domain || url.hostname.endsWith(`.${domain}`);

/** What [link] points at, or null when it is no playlist or album this can read. */
export function place(link: string): Place | null {
  const uri = /^spotify:(playlist|album):([A-Za-z0-9]{22})$/.exec(link);
  if (uri) return { service: 'Spotify', id: uri[2]!, album: uri[1] === 'album', url: link };
  const url = parse(link);
  if (!url) return null;
  const path = url.pathname;
  const found = (service: LinkService, match: RegExpExecArray | null, to = link): Place | null =>
    match && { service, id: match[2]!, album: match[1]!.startsWith('album'), url: to };
  if (isAt(url, 'spotify.com')) return found('Spotify', /\/(playlist|album)\/([A-Za-z0-9]{22})(?:\/|$)/.exec(path));
  if (isAt(url, 'music.apple.com')) return found('Apple Music', /\/(playlist|album)\/(?:[^/]+\/)?([A-Za-z0-9._-]+)\/?$/.exec(path), `https://music.apple.com${path}`);
  if (isAt(url, 'deezer.com')) return found('Deezer', /\/(playlist|album)\/(\d+)/.exec(path));
  // Every country's shop has its own address, and a list opens at the one it was shared from.
  if (AMAZON.test(url.hostname)) {
    const match = /\/(user-playlists|playlists|albums)\/([A-Za-z0-9]{8,60})(?:\/|$)/.exec(path);
    return found('Amazon Music', match, `https://${url.hostname}/embed/${match?.[2]}`);
  }
  if (isAt(url, 'jiosaavn.com')) {
    const parts = path.split('/').filter(Boolean);
    const before = parts.slice(0, -1);
    const album = before.includes('album');
    return album || before.includes('featured') || before.includes('playlist') ? { service: 'JioSaavn', id: parts.at(-1)!, album, url: link } : null;
  }
  if (isAt(url, 'youtube.com') || isAt(url, 'youtu.be')) {
    const id = url.searchParams.get('list');
    return id && /^[A-Za-z0-9_-]+$/.test(id) ? { service: 'YouTube', id, album: false, url: `https://www.youtube.com/playlist?list=${id}` } : null;
  }
  return null;
}

/** Follows a short link by hand, and only to the services themselves. */
async function unfold(link: string, ask: Ask): Promise<string> {
  let at = link.replace(/^http:/i, 'https:');
  for (let step = 0; step < 6; step++) {
    if (place(at)) return at;
    const answer = await ask(at);
    if (answer.status < 300 || answer.status > 399 || !answer.location) {
      return (answer.status === 200 && /https:\/\/(?:open\.spotify\.com|www\.deezer\.com)\/[^\s"'<>\\]*(?:playlist|album)\/[A-Za-z0-9]+/.exec(answer.body)?.[0]) || at;
    }
    const next = parse(new URL(answer.location, at).toString());
    if (next?.protocol !== 'https:' || ![...SHORT, 'spotify.com', 'deezer.com', 'app.link'].some((domain) => isAt(next, domain))) return link;
    at = next.toString();
  }
  return at;
}

// ---- Reading ----

type Json = unknown;
const at = (value: Json, ...path: string[]): Json =>
  path.reduce<Json>((inner, name) => (inner && typeof inner === 'object' && !Array.isArray(inner) ? (inner as Record<string, Json>)[name] : undefined), value);
const rows = (value: Json): Json[] => (Array.isArray(value) ? value : []);
const text = (value: Json, name: string): string | null => {
  const inner = at(value, name);
  return typeof inner === 'string' ? inner : typeof inner === 'number' ? String(inner) : null;
};
const number = (value: Json, name: string): number => Number(text(value, name)) || 0;

export function plain(html: string): string {
  return html
    .replace(/&#(x?)([0-9a-f]{1,6});/gi, (whole, hex: string, digits: string) => {
      const code = parseInt(digits, hex ? 16 : 10);
      return code <= 0x10ffff ? String.fromCodePoint(code) : whole;
    })
    .replace(/&quot;/g, '"').replace(/&nbsp;/g, ' ').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
    .replace(/\u200e/g, '')
    .trim();
}

function json(body: string): Json {
  try {
    return JSON.parse(body) as Json;
  } catch {
    throw new LinkError('The service sent something unexpected. Try again in a minute.');
  }
}

function script(html: string, id: string): Json | null {
  const body = new RegExp(`<script[^>]*id="${id}"[^>]*>([\\s\\S]*?)</script>`).exec(html)?.[1];
  return body ? json(body) : null;
}

async function get(url: string, ask: Ask, headers?: Record<string, string>): Promise<string> {
  let answer = await ask(url, headers);
  // Only a step within the same service, as from one country's address to another's.
  if (answer.status >= 300 && answer.status < 400 && answer.location) {
    const next = new URL(answer.location, url);
    if (next.protocol === 'https:' && next.host === new URL(url).host) answer = await ask(next.toString(), headers);
  }
  if (answer.status === 200) return answer.body;
  if (answer.status === 403 || answer.status === 404) throw new LinkError(PRIVATE);
  if (answer.status === 429) throw new LinkError('Too many requests. Try again in a minute.');
  throw new LinkError(`${new URL(url).host} answered ${answer.status}`);
}

type Read = Pick<LinkedList, 'name' | 'tracks'> & { cutShort?: boolean };

/** Spotify's page for showing a list on other sites, and the visitor pass that comes with it. */
export function spotifyEmbed(html: string): Read & { token: string | null } {
  const data = script(html, '__NEXT_DATA__');
  if (!data) throw new LinkError('Spotify’s page has changed, so this link cannot be read');
  const state = at(data, 'props', 'pageProps', 'state');
  const entity = at(state, 'data', 'entity');
  if (!entity) throw new LinkError(PRIVATE);
  const tracks = rows(at(entity, 'trackList')).flatMap((row) => {
    const title = text(row, 'title')?.trim();
    return title ? [{ title, artist: (text(row, 'subtitle') ?? '').replace(/\u00a0/g, ' ').trim(), durationMs: number(row, 'duration'), imageUrl: null }] : [];
  });
  return { name: text(entity, 'name') ?? text(entity, 'title') ?? 'Spotify Playlist', tracks, token: text(at(state, 'settings', 'session'), 'accessToken') };
}

/** The songs on one page past the first hundred, and how many rows it had, for podcasts and local files are skipped. */
export function spotifyPage(content: Json): { tracks: LinkedTrack[]; seen: number } {
  const items = rows(at(content, 'items'));
  const tracks = items.flatMap((item) => {
    const data = at(item, 'itemV2', 'data');
    const title = text(data, 'name')?.trim();
    const artists = rows(at(data, 'artists', 'items')).flatMap((artist) => text(at(artist, 'profile'), 'name') ?? []);
    if (!title || !artists.length) return [];
    return [{ title, artist: artists.join(', '), durationMs: number(at(data, 'trackDuration') ?? at(data, 'duration'), 'totalMilliseconds'), imageUrl: null }];
  });
  return { tracks, seen: items.length };
}

async function spotify(where: Place, ask: Ask): Promise<Read> {
  const { token, ...list } = spotifyEmbed(await get(`https://open.spotify.com/embed/${where.album ? 'album' : 'playlist'}/${where.id}`, ask));
  if (list.tracks.length < PAGE || where.album) return list;
  // The page stops at 100 songs. The same page's own visitor pass opens the rest.
  if (!token) return { ...list, cutShort: true };
  const more: LinkedTrack[] = [];
  try {
    for (let offset = PAGE; offset < MOST; ) {
      const question = new URLSearchParams({
        operationName: 'fetchPlaylist',
        variables: JSON.stringify({ uri: `spotify:playlist:${where.id}`, offset, limit: PAGE, enableWatchFeedEntrypoint: false }),
        extensions: JSON.stringify({ persistedQuery: { version: 1, sha256Hash: PLAYLIST_QUERY } }),
      });
      const page = json(await get(`https://api-partner.spotify.com/pathfinder/v1/query?${question}`, ask, { Authorization: `Bearer ${token}`, 'App-platform': 'WebPlayer', Accept: 'application/json' }));
      const content = at(page, 'data', 'playlistV2', 'content');
      const { tracks, seen } = spotifyPage(content);
      more.push(...tracks);
      offset += seen;
      if (!seen || offset >= number(content, 'totalCount')) return { ...list, tracks: [...list.tracks, ...more], cutShort: !content };
    }
  } catch {
    return { ...list, tracks: [...list.tracks, ...more], cutShort: true };
  }
  return { ...list, tracks: [...list.tracks, ...more], cutShort: true };
}

const once = (tracks: LinkedTrack[]) => [...new Map(tracks.map((t) => [`${t.title}\n${t.artist}\n${t.durationMs}`, t])).values()];

export function apple(html: string): Read {
  const data = script(html, 'serialized-server-data');
  if (!data) throw new LinkError('Apple Music’s page has changed, so this link cannot be read');
  const tracks: LinkedTrack[] = [];
  const walk = (value: Json): void => {
    if (Array.isArray(value)) return value.forEach(walk);
    if (!value || typeof value !== 'object') return;
    const title = text(value, 'title');
    if (title !== null && 'artistName' in value && number(value, 'duration') > 0) tracks.push({ title, artist: text(value, 'artistName') ?? '', durationMs: number(value, 'duration'), imageUrl: null });
    else Object.values(value).forEach(walk);
  };
  walk(data);
  const named = /<meta[^>]*property="og:title"[^>]*content="([^"]*)"/.exec(html)?.[1] ?? '';
  return { name: plain(named).replace(/ on Apple Music$/, '') || 'Apple Music Playlist', tracks: once(tracks) };
}

/** Amazon's page for showing a list on other sites. It has every song, though not how long they are. */
export function amazon(html: string): Read {
  const inside = (row: string, name: string) =>
    plain(new RegExp(`class="${name}[^"]*"[^>]*>\\s*(?:<a[^>]*>)?\\s*([^<]*)`).exec(row)?.[1] ?? '').replace(/\s+/g, ' ');
  const tracks = html.split(/<li[^>]*class="trackItem/).slice(1).flatMap((row) => {
    // Amazon marks its editions in the title itself, which no other service does.
    const title = inside(row, 'trackListTitle').replace(/\s*\[(?:Explicit|Clean)]/gi, '').trim();
    return title ? [{ title, artist: inside(row, 'trackListArtist'), durationMs: 0, imageUrl: null }] : [];
  });
  const said = Number(/(\d+) songs?\b/.exec(html.split('tracksContainer')[0]!)?.[1] ?? 0);
  return { name: plain(/id="contentTitle"[^>]*>([^<]*)/.exec(html)?.[1] ?? '') || 'Amazon Music Playlist', tracks, cutShort: said > tracks.length };
}

export const deezerPage = (page: Json): LinkedTrack[] =>
  rows(at(page, 'data')).flatMap((row) => {
    const title = text(row, 'title');
    return title ? [{ title, artist: text(at(row, 'artist'), 'name') ?? '', durationMs: number(row, 'duration') * 1000, imageUrl: text(at(row, 'album'), 'cover_medium') }] : [];
  });

async function deezer(where: Place, ask: Ask): Promise<Read> {
  const home = `https://api.deezer.com/${where.album ? 'album' : 'playlist'}/${where.id}`;
  const about = json(await get(home, ask));
  if (at(about, 'error')) throw new LinkError(PRIVATE);
  const tracks: LinkedTrack[] = [];
  while (tracks.length < MOST) {
    const page = json(await get(`${home}/tracks?limit=${PAGE}&index=${tracks.length}`, ask));
    const some = deezerPage(page);
    tracks.push(...some);
    if (!some.length || !text(page, 'next')) break;
  }
  return { name: text(about, 'title') ?? 'Deezer Playlist', tracks };
}

/** JioSaavn's catalogue only: what is in the list, never its audio. */
export const saavnTracks = (value: Json): LinkedTrack[] =>
  rows(value).flatMap((row) => {
    const title = text(row, 'title');
    if (!title || (text(row, 'type') ?? 'song') !== 'song') return [];
    const more = at(row, 'more_info');
    const artists = rows(at(more, 'artistMap', 'primary_artists')).flatMap((artist) => text(artist, 'name') ?? []);
    const image = text(row, 'image')?.replace('http://', 'https://').replace(/-(50x50|150x150)\./, '-500x500.');
    return [{ title: plain(title), artist: plain(artists.join(', ') || (text(row, 'subtitle') ?? '').split(' - ')[0]!), durationMs: number(more, 'duration') * 1000, imageUrl: image ?? null }];
  });

async function saavn(where: Place, ask: Ask): Promise<Read> {
  const found: LinkedTrack[] = [];
  let name = 'JioSaavn Playlist';
  for (let page = 1; page <= 40; page++) {
    const root = json(await get(`${SAAVN}&__call=webapi.get&token=${encodeURIComponent(where.id)}&type=${where.album ? 'album' : 'playlist'}&n=50&p=${page}`, ask));
    const title = text(root, 'title');
    if (page === 1 && !title) throw new LinkError(PRIVATE);
    if (page === 1) name = plain(title!);
    const some = saavnTracks(at(root, 'list'));
    found.push(...some);
    if (!some.length || where.album || found.length >= number(root, 'list_count')) break;
  }
  return { name, tracks: once(found) };
}

/** Reads the list behind whatever was pasted. */
export async function readPlaylistLink(pasted: string, ask: Ask): Promise<LinkedList> {
  const link = linkIn(pasted);
  if (!link) throw new LinkError('Paste a playlist link first');
  const url = parse(link);
  const where = place(url && SHORT.some((domain) => isAt(url, domain)) ? await unfold(link, ask) : link);
  if (!where) throw new LinkError(UNREADABLE);
  if (where.service === 'YouTube') return { service: 'YouTube', name: '', tracks: [], cutShort: false, youtubeId: where.id };
  const list: Read =
    where.service === 'Spotify' ? await spotify(where, ask)
    : where.service === 'Apple Music' ? apple(await get(where.url, ask))
    : where.service === 'Amazon Music' ? amazon(await get(where.url, ask))
    : where.service === 'Deezer' ? await deezer(where, ask)
    : await saavn(where, ask);
  if (!list.tracks.length) throw new LinkError('There are no songs in that playlist, or it is private');
  return { service: where.service, name: list.name, tracks: list.tracks, cutShort: list.cutShort === true, youtubeId: null };
}
