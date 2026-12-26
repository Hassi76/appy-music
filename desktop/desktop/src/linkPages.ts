import { net } from 'electron';
import type { Answer } from './playlistLink';

const AGENT = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const MOST = 12 * 1024 * 1024;
const TIMEOUT = 25_000;

/** One page, without cookies. A redirect is handed back instead of followed, so the reader decides where it may lead. */
export function askForPage(url: string, headers: Record<string, string> = {}): Promise<Answer> {
  return new Promise((resolve, reject) => {
    const request = net.request({ url, redirect: 'manual', credentials: 'omit' });
    const timer = setTimeout(() => {
      reject(new Error('timed out'));
      request.abort();
    }, TIMEOUT);
    const done = (answer: Answer) => {
      clearTimeout(timer);
      resolve(answer);
    };
    const failed = (error: Error) => {
      clearTimeout(timer);
      reject(error);
    };
    for (const [name, value] of Object.entries({ 'User-Agent': AGENT, 'Accept-Language': 'en', ...headers })) request.setHeader(name, value);
    request.on('redirect', (status, _method, location) => {
      done({ status, location, body: '' });
      request.abort();
    });
    request.on('response', (response) => {
      const parts: Buffer[] = [];
      let size = 0;
      response.on('data', (part) => {
        size += part.length;
        if (size > MOST) {
          failed(new Error('too big'));
          request.abort();
        } else parts.push(part);
      });
      response.on('end', () => done({ status: response.statusCode, location: null, body: Buffer.concat(parts).toString('utf8') }));
      response.on('error', failed);
    });
    request.on('error', failed);
    request.end();
  });
}
