// Starts the built app as a listener would, and checks that it draws its pages and reads a playlist link.
// usage: node try-app.mjs <program> <folder for pictures>
import { spawn } from 'node:child_process';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const [program, out] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const wait = (ms) => new Promise((done) => setTimeout(done, ms));
const app = spawn(program, ['--remote-debugging-port=9333', `--user-data-dir=${mkdtempSync(join(tmpdir(), 'appy-'))}`], { stdio: 'inherit' });
let ended = null;
app.on('exit', (code, signal) => (ended = signal ?? code));
app.on('error', (error) => (ended = error.message));

async function page() {
  for (let i = 0; i < 90; i++) {
    if (ended !== null) throw new Error(`the app closed by itself: ${ended}`);
    try {
      const list = await (await fetch('http://127.0.0.1:9333/json')).json();
      const found = list.find((one) => one.type === 'page' && one.url.startsWith('app://') && !one.url.includes('tray'));
      if (found) return found.webSocketDebuggerUrl;
    } catch {}
    await wait(1000);
  }
  throw new Error('no window after 90 seconds');
}

try {
  const socket = new WebSocket(await page());
  await new Promise((done, fail) => ((socket.onopen = done), (socket.onerror = fail)));
  let id = 0;
  const call = (method, params = {}) =>
    new Promise((done, fail) => {
      const mine = ++id;
      const hear = ({ data }) => {
        const answer = JSON.parse(data);
        if (answer.id !== mine) return;
        socket.removeEventListener('message', hear);
        answer.error ? fail(new Error(answer.error.message)) : done(answer.result);
      };
      socket.addEventListener('message', hear);
      socket.send(JSON.stringify({ id: mine, method, params }));
    });
  const run = async (expression) => {
    const { result, exceptionDetails } = await call('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  };
  const picture = async (name) => writeFileSync(join(out, `${name}.png`), Buffer.from((await call('Page.captureScreenshot')).data, 'base64'));
  const until = async (what, expression) => {
    for (let i = 0; i < 40; i++) {
      // A page that is still loading has nothing to ask yet.
      if (await run(expression).catch(() => false)) return console.log('ok:', what);
      await wait(500);
    }
    await picture('failed');
    throw new Error(`never happened: ${what}\n${(await run('document.body.innerText').catch(String)).slice(0, 600)}`);
  };

  await until('the sidebar is there', `document.body.innerText.includes('Import From a Link')`);
  await wait(4000);
  await picture('home');
  await run(`[...document.querySelectorAll('a')].find((a) => a.textContent.includes('Import From a Link')).click()`);
  await until('the import page opens', `!!document.querySelector('[aria-label="Playlist link"]')`);
  const read = JSON.parse(await run(`bitchordDesktop.links.read('https://www.deezer.com/en/playlist/3155776842').then(JSON.stringify)`));
  if (!read.tracks?.length) throw new Error(`the link was not read: ${JSON.stringify(read).slice(0, 200)}`);
  console.log(`ok: a playlist link was read, ${read.name}, ${read.tracks.length} songs`);
  await picture('import');
  await run(`history.pushState(null, '', '/settings/appearance'); dispatchEvent(new PopStateEvent('popstate'))`);
  await until('the settings open', `document.body.innerText.includes('Glass Effects')`);
  await picture('settings');
  await wait(10_000);
  if (ended !== null) throw new Error(`the app closed by itself: ${ended}`);
  console.log('ok: still running');
  app.kill();
  process.exit(0);
} catch (error) {
  console.error('FAILED', error);
  app.kill();
  process.exit(1);
}
