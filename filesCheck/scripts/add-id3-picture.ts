/**
 * Add the character cover of each bot to the ID3 tags of its mp3 files.
 *
 * Covers come from the Minsi PR #121 assets (filesCheck/assets/covers/<bot id>.png).
 * Use --prefix=<id> to restrict the run (e.g. --prefix=rphjb). The default is a
 * dry run; pass --apply to write the tags.
 *
 * Before any in-place write the original file is copied to
 * ~/sBots-filesCheck-backup/<bot id>/<filename>. Wait for cloud sync to finish
 * after an applied run.
 */
import { createHash } from 'node:crypto';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import * as NodeID3 from 'node-id3';

import { bots } from '../src/Config';

const coversDir = path.join(__dirname, '..', 'assets', 'covers');
const backupRoot = path.join(os.homedir(), 'sBots-filesCheck-backup');

const args = process.argv.slice(2);
const apply = args.includes('--apply');
const prefixes = args
  .filter((arg) => arg.startsWith('--prefix='))
  .map((arg) => arg.slice('--prefix='.length).toLowerCase());

const summary = { scanned: 0, alreadyTagged: 0, changed: 0, failed: 0 };

const coverForBot = (botId: string): Buffer | undefined => {
  const coverPath = path.join(coversDir, `${botId}.png`);
  if (!fs.existsSync(coverPath)) {
    console.log(`[skip] ${botId}: no cover at ${coverPath}`);
    return undefined;
  }
  return fs.readFileSync(coverPath);
};

const fingerprint = (file: string): string => {
  const hash = createHash('sha256');
  const descriptor = fs.openSync(file, 'r');
  try {
    const buffer = Buffer.allocUnsafe(1024 * 1024);
    let bytesRead = 0;
    while (
      (bytesRead = fs.readSync(descriptor, buffer, 0, buffer.length, null)) > 0
    ) {
      hash.update(buffer.subarray(0, bytesRead));
    }
  } finally {
    fs.closeSync(descriptor);
  }
  return hash.digest('hex');
};

const backup = (file: string, botId: string): string => {
  const dir = path.join(backupRoot, botId);
  fs.mkdirSync(dir, { recursive: true });
  const base = path.join(dir, path.basename(file));
  if (!fs.existsSync(base)) {
    fs.copyFileSync(file, base);
    return base;
  }
  if (fingerprint(base) === fingerprint(file)) return base;

  // A different original must not reuse (or overwrite) an earlier backup.
  let index = 1;
  while (fs.existsSync(`${base}.${index}`)) index += 1;
  const distinct = `${base}.${index}`;
  fs.copyFileSync(file, distinct);
  return distinct;
};

const tagFile = (file: string, botId: string, imageBuffer: Buffer): boolean => {
  const backupPath = backup(file, botId);
  try {
    const result = NodeID3.update(
      {
        image: {
          mime: 'image/png',
          type: { id: 3 }, // ID3 front cover
          description: 'Front Cover',
          imageBuffer,
        },
      },
      file
    );
    if (result !== true) {
      throw result instanceof Error
        ? result
        : new Error(`node-id3 update returned ${String(result)}`);
    }
    const tags = NodeID3.read(file);
    const written = tags.image;
    const size =
      written && typeof written === 'object' ? written.imageBuffer.length : 0;
    if (size !== imageBuffer.length) {
      throw new Error(`verification failed: image size ${size}`);
    }
    console.log(`[tagged] ${path.basename(file)} (backup: ${backupPath})`);
    return true;
  } catch (error) {
    try {
      fs.copyFileSync(backupPath, file);
    } catch (restoreError) {
      console.error(`[restore-failed] ${file}: ${String(restoreError)}`);
    }
    console.error(`[failed] ${file}: ${String(error)}`);
    return false;
  }
};

for (const bot of bots) {
  if (prefixes.length > 0 && !prefixes.includes(bot.id)) continue;

  const imageBuffer = coverForBot(bot.id);
  if (!imageBuffer) continue;

  const dir = path.join(os.homedir(), bot.filePath);
  if (!fs.existsSync(dir)) {
    console.log(`[skip] ${bot.id}: folder not synced: ${dir}`);
    continue;
  }

  for (const name of fs.readdirSync(dir)) {
    if (!name.startsWith(`${bot.id}_`) || !name.endsWith('.mp3')) continue;
    const file = path.join(dir, name);
    summary.scanned += 1;
    try {
      const tags = NodeID3.read(file);
      if (tags.image) {
        summary.alreadyTagged += 1;
        continue;
      }
    } catch (error) {
      summary.failed += 1;
      console.error(`[failed] ${file}: cannot read tags: ${String(error)}`);
      continue;
    }

    if (!apply) {
      console.log(`[dry-run] would tag ${name}`);
      continue;
    }
    if (tagFile(file, bot.id, imageBuffer)) summary.changed += 1;
    else summary.failed += 1;
  }
}

console.log(
  `[add-id3-picture] ${apply ? 'applied' : 'dry run'}: ${JSON.stringify(summary)}`
);
if (summary.failed > 0) process.exitCode = 1;
