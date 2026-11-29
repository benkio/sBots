# filesCheck — ID3 picture enforcement (2026-11-29)

## Summary

- `filesCheck` now reports an error when an mp3 has no embedded picture (APIC tag).
- Scanned 2061 mp3 files: 2059 lacked a picture, 2 already had one (`abar_Libellista.mp3`, `abar_Nanerottolo.mp3`).
- Added the character covers from Minsi PR #121 (`public/covers/<prefix>.png`, copied to `filesCheck/assets/covers/`) to 2031 mp3 files across 8 bots. 0 failures.
- 28 `cala` mp3 files remain without a picture: Minsi PR #121 has no `cala.png` cover.

## Actions taken

| bot   | files tagged | already tagged | cover                     | backup path                        | list.json alignment       |
| ----- | ------------ | -------------- | ------------------------- | ---------------------------------- | ------------------------- |
| rphjb | 1020         | 0              | `assets/covers/rphjb.png` | `~/sBots-filesCheck-backup/rphjb/` | unchanged filenames/links |
| ytai  | 146          | 0              | `assets/covers/ytai.png`  | `~/sBots-filesCheck-backup/ytai/`  | unchanged filenames/links |
| mos   | 102          | 0              | `assets/covers/mos.png`   | `~/sBots-filesCheck-backup/mos/`   | unchanged filenames/links |
| abar  | 92           | 2              | `assets/covers/abar.png`  | `~/sBots-filesCheck-backup/abar/`  | unchanged filenames/links |
| xah   | 472          | 0              | `assets/covers/xah.png`   | `~/sBots-filesCheck-backup/xah/`   | unchanged filenames/links |
| orl   | 36           | 0              | `assets/covers/orl.png`   | `~/sBots-filesCheck-backup/orl/`   | unchanged filenames/links |
| pino  | 102          | 0              | `assets/covers/pino.png`  | `~/sBots-filesCheck-backup/pino/`  | unchanged filenames/links |
| sgar  | 61           | 0              | `assets/covers/sgar.png`  | `~/sBots-filesCheck-backup/sgar/`  | unchanged filenames/links |

Commands:

```
cd filesCheck
npm run start | tee /tmp/filesCheck-picture-output.txt
npm run add-id3-picture -- --apply            # all bots with a cover
npm run add-id3-picture -- --apply --prefix=rphjb --prefix=ytai --prefix=mos
npm run start | tee /tmp/filesCheck-picture-after.txt
```

Tag write: `NodeID3.update({ image: { mime: 'image/png', type: { id: 3 }, description: 'Front Cover', imageBuffer } }, file)`, verified by reading back the image buffer size; title and artist tags are preserved.

Cloud sync is the agent's duty: Dropbox (Maestral) and Mega sync were checked after the writes. No filenames or share links changed, so `*_list.json` needed no edits.

## Needs human review

- `cala` — 28 mp3 files without a picture. Minsi PR #121 provides no `cala.png`; a character cover must be supplied before running `npm --prefix filesCheck run add-id3-picture -- --apply --prefix=cala` from the repository root.
- `.DS_Store` — pre-existing "file doesn't comply to expected filename" warning, unrelated to this change.

## Residual output

After the applied run, `npm run start` reports 28 `doesn't contain a picture` errors (all `cala`) and one `.DS_Store` warning.

## Backups

Originals are in `~/sBots-filesCheck-backup/<bot id>/<filename>`; if a file is later replaced by a different original, the script saves it as `<filename>.1`, `<filename>.2`, etc. rather than overwriting the first backup. Keep them until the changes are reviewed, then delete them.
