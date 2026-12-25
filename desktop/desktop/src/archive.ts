/**
 * The Internet Archive's free lossless music, built in. It answers the addon
 * protocol (`manifest.json`, `search`, `stream/{id}`) at an address that only
 * exists inside this app, so the page treats it as one more addon: it can be
 * switched off or removed, and nothing has to be set up.
 *
 * What it finds is concerts by bands that allow taping (etree) and labels that
 * give their music away (netlabels), as FLAC. No account and no key.
 */
export const ARCHIVE_HOST = 'archive.appymusic.local';

export type ReadJson = (url: string) => Promise<unknown>;
type Fields = Record<string, unknown>;

const HOME = 'https://archive.org';
const ITEMS = 8;
const PER_ITEM = 5;

const record = (value: unknown): Fields => (value && typeof value === 'object' && !Array.isArray(value) ? (value as Fields) : {});
const list = (value: unknown): Fields[] => (Array.isArray(value) ? value.map(record) : []);
const text = (value: unknown): string => {
  const one: unknown = Array.isArray(value) ? value[0] : value;
  return typeof one === 'string' || typeof one === 'number' ? String(one) : '';
};
const truthy = (value: unknown): boolean => value === true || text(value) === 'true';

export const plain = (value: string): string =>
  value.normalize('NFD').replace(/\p{M}+/gu, '').toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();

/** `3:45`, `1:02:03` or `225.4`, in seconds. */
export function seconds(value: unknown): number | null {
  const parts = text(value).split(':').map(Number);
  const total = parts.reduce((sum, part) => sum * 60 + part, 0);
  return Number.isFinite(total) && total > 0 ? total : null;
}

const titleOf = (file: Fields): string =>
  text(file.title) || text(file.name).split('/').pop()!.replace(/\.flac$/i, '').replace(/_/g, ' ').replace(/^\d{1,3}\s*[-. ]\s*/, '').trim();

async function search(query: string, read: ReadJson): Promise<Fields[]> {
  const words = plain(query).split(' ').filter(Boolean);
  if (!words.length) return [];
  const ask = new URLSearchParams({
    q: `(${words.join(' AND ')}) AND mediatype:(audio OR etree) AND collection:(etree OR netlabels) AND format:Flac`,
    'fl[]': 'identifier',
    'sort[]': 'downloads desc',
    rows: String(ITEMS),
    output: 'json',
  });
  const ids = list(record(record(await read(`${HOME}/advancedsearch.php?${ask}`)).response).docs).map((doc) => text(doc.identifier)).filter(Boolean);
  const items = await Promise.all(
    ids.map(async (id) => {
      try {
        const item = record(await read(`${HOME}/metadata/${encodeURIComponent(id)}`));
        const about = record(item.metadata);
        if (truthy(about['access-restricted-item'])) return [];
        const artist = text(about.creator);
        const asked = words.filter((word) => !plain(artist).split(' ').includes(word));
        return list(item.files)
          .filter((file) => /\.flac$/i.test(text(file.name)) && !truthy(file.private))
          .map((file) => {
            const title = titleOf(file);
            const named = asked.length > 0 && asked.every((word) => plain(title).includes(word));
            return {
              named,
              track: { id: `${id}/${text(file.name)}`, title, artist, album: text(about.title), duration: seconds(file.length), artworkURL: `${HOME}/services/img/${encodeURIComponent(id)}`, format: 'flac' },
            };
          });
      } catch {
        // One recording that can't be read leaves the others standing.
        return [];
      }
    }),
  );
  // Songs asked for by name come first, then a few from each recording.
  return [...items.flatMap((item) => item.filter((row) => row.named)), ...items.flatMap((item) => item.filter((row) => !row.named).slice(0, PER_ITEM))].map((row) => row.track);
}

/** The answer for [url] at ARCHIVE_HOST. */
export async function archiveAnswer(url: URL, read: ReadJson): Promise<{ status: number; body: unknown }> {
  const path = url.pathname;
  if (path === '/manifest.json') {
    return { status: 200, body: { id: 'appy.internet-archive', name: 'Internet Archive (free FLAC)', version: '1.0.0', resources: ['search', 'stream'] } };
  }
  if (path === '/search') {
    // With a title and artist the app is looking for a better copy of a record that is playing. These are concerts, never that record.
    const looking = url.searchParams.has('title') || url.searchParams.has('artist');
    return { status: 200, body: { tracks: looking ? [] : await search(url.searchParams.get('q') ?? '', read) } };
  }
  if (path.startsWith('/stream/')) {
    const name = decodeURIComponent(path.slice('/stream/'.length));
    return { status: 200, body: { url: `${HOME}/download/${name.split('/').map(encodeURIComponent).join('/')}`, format: 'flac', codec: 'flac', quality: 'Lossless' } };
  }
  return { status: 404, body: {} };
}
