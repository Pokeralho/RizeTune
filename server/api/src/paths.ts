import { join, resolve, sep } from 'node:path';
import { config } from './config.ts';

/** Resolve a library-relative path, refusing anything that escapes LIBRARY_DIR. */
export function libraryPath(rel: string): string {
  const root = resolve(config.libraryDir);
  const abs = resolve(join(root, rel));
  if (abs !== root && !abs.startsWith(root + sep)) throw new Error('path escapes library root');
  return abs;
}

/** Filesystem-safe name segment (keeps unicode letters; strips separators and reserved chars). */
export function safeName(s: string, max = 120): string {
  const cleaned = s.normalize('NFC').replace(/[\\/:*?"<>|\u0000-\u001f]/g, ' ').replace(/\s+/g, ' ').trim().replace(/^\.+|\.+$/g, '');
  return (cleaned || '_').slice(0, max).trim();
}
