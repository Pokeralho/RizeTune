import { createHash } from 'node:crypto';
import { access, mkdir, readdir, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import sharp from 'sharp';
import { config, COVER_SIZES } from './config.ts';

const FOLDER_ART = ['cover', 'folder', 'front', 'album', 'albumart'];
const IMG_EXT = ['.jpg', '.jpeg', '.png', '.webp'];

export function coverDir(hash: string): string {
  return join(config.assetsDir, 'covers', hash);
}

/** Store an image as WebP thumbnails on the SSD cache. Returns its content hash (dedupes identical art). */
export async function storeCover(data: Uint8Array): Promise<string | null> {
  const hash = createHash('sha1').update(data).digest('hex');
  const dir = coverDir(hash);
  try {
    await access(join(dir, `${COVER_SIZES.at(-1)}.webp`));
    return hash; // already cached
  } catch { /* generate */ }
  try {
    await mkdir(dir, { recursive: true });
    const base = sharp(data, { failOn: 'none' }).rotate();
    await Promise.all(COVER_SIZES.map((s) =>
      base.clone()
        .resize(s, s, { fit: 'cover', withoutEnlargement: true })
        .webp({ quality: s <= 128 ? 75 : 82 })
        .toFile(join(dir, `${s}.webp`))));
    return hash;
  } catch {
    return null; // corrupt/unsupported embedded image — not fatal for the scan
  }
}

const folderArtCache = new Map<string, Promise<Uint8Array | null>>();

/** Find cover.jpg / folder.png / ... next to the audio file (case-insensitive). Cached per directory per scan. */
export function findFolderArt(dir: string): Promise<Uint8Array | null> {
  let p = folderArtCache.get(dir);
  if (!p) {
    p = (async () => {
      try {
        const files = await readdir(dir);
        for (const name of FOLDER_ART) {
          const hit = files.find((f) => {
            const l = f.toLowerCase();
            return IMG_EXT.some((e) => l === name + e);
          });
          if (hit) return new Uint8Array(await readFile(join(dir, hit)));
        }
      } catch { /* ignore */ }
      return null;
    })();
    folderArtCache.set(dir, p);
  }
  return p;
}

export function resetFolderArtCache(): void {
  folderArtCache.clear();
}
