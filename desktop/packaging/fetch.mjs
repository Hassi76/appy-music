// Fetches Electron's official builds for the other systems into its own cache, checked against the published SHA-256.
import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';
import { realpathSync } from 'node:fs';
const desktop = process.argv[2];
const electron = realpathSync(`${desktop}/node_modules/electron/package.json`);
const get = createRequire(electron).resolve('@electron/get');
const { downloadArtifact } = await import(pathToFileURL(get).href);
const { version } = createRequire(electron)(electron);
const files = await Promise.all([['linux', 'x64'], ['darwin', 'arm64'], ['darwin', 'x64']].map(async ([platform, arch]) =>
  `${platform}-${arch}=${await downloadArtifact({ version, artifactName: 'electron', platform, arch })}`));
console.log(files.join('\n'));
