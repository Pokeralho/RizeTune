// Tag reader for the local edition: ID3v2/ID3v1 (MP3), FLAC, Ogg Vorbis/Opus, MP4/M4A (AAC/ALAC), WAV, AIFF/AIFC,
// WavPack and Monkey's Audio (APEv2 tags), DSD (DSF / DSDIFF) and WebM/Matroska audio.
// Reads only the bytes it needs (File.slice), so scanning a big library stays fast.

const td8 = new TextDecoder('utf-8'), tdL1 = new TextDecoder('latin1'), td16le = new TextDecoder('utf-16le'), td16be = new TextDecoder('utf-16be');
const slice = async (f, a, b) => new Uint8Array(await f.slice(Math.max(0, a), Math.min(f.size, b)).arrayBuffer());
const be32 = (b, o) => ((b[o] << 24) >>> 0) + (b[o + 1] << 16) + (b[o + 2] << 8) + b[o + 3];
const le32 = (b, o) => (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0;
const be16 = (b, o) => (b[o] << 8) | b[o + 1];
const le16 = (b, o) => b[o] | (b[o + 1] << 8);
const le64 = (b, o) => le32(b, o) + le32(b, o + 4) * 2 ** 32;
const be64 = (b, o) => be32(b, o) * 2 ** 32 + be32(b, o + 4);
const str = (b, a, n) => tdL1.decode(b.subarray(a, a + n));
const syncsafe = (b, o) => (b[o] << 21) | (b[o + 1] << 14) | (b[o + 2] << 7) | b[o + 3];

const GENRES = ['Blues', 'Classic Rock', 'Country', 'Dance', 'Disco', 'Funk', 'Grunge', 'Hip-Hop', 'Jazz', 'Metal', 'New Age', 'Oldies', 'Other', 'Pop', 'R&B', 'Rap', 'Reggae', 'Rock', 'Techno', 'Industrial', 'Alternative', 'Ska', 'Death Metal', 'Pranks', 'Soundtrack', 'Euro-Techno', 'Ambient', 'Trip-Hop', 'Vocal', 'Jazz+Funk', 'Fusion', 'Trance', 'Classical', 'Instrumental', 'Acid', 'House', 'Game', 'Sound Clip', 'Gospel', 'Noise', 'Alternative Rock', 'Bass', 'Soul', 'Punk', 'Space', 'Meditative', 'Instrumental Pop', 'Instrumental Rock', 'Ethnic', 'Gothic', 'Darkwave', 'Techno-Industrial', 'Electronic', 'Pop-Folk', 'Eurodance', 'Dream', 'Southern Rock', 'Comedy', 'Cult', 'Gangsta', 'Top 40', 'Christian Rap', 'Pop/Funk', 'Jungle', 'Native American', 'Cabaret', 'New Wave', 'Psychedelic', 'Rave', 'Showtunes', 'Trailer', 'Lo-Fi', 'Tribal', 'Acid Punk', 'Acid Jazz', 'Polka', 'Retro', 'Musical', 'Rock & Roll', 'Hard Rock'];
const genreName = (g) => {
  if (!g) return null;
  const m = /^\(?(\d{1,3})\)?$/.exec(g.trim()) || /^\((\d{1,3})\)/.exec(g.trim());
  if (m && GENRES[+m[1]]) return g.trim().replace(/^\(\d+\)/, '') || GENRES[+m[1]];
  return g.trim() || null;
};
const num = (s) => { const m = /^\s*(\d+)/.exec(s ?? ''); return m ? +m[1] : null; };
const year = (s) => { const m = /(\d{4})/.exec(s ?? ''); return m ? +m[1] : null; };
const gainDb = (s) => { const m = /(-?\+?\d+(?:[.,]\d+)?)\s*dB?/i.exec(s ?? ''); return m ? parseFloat(m[1].replace(',', '.').replace('+', '')) : null; };

/** Vorbis-comment style key/value pairs → our fields (shared by FLAC, Ogg and MP4 freeform atoms). */
function applyComments(out, kv) {
  const g = (k) => kv[k]?.[0];
  out.title ??= g('TITLE'); out.artist ??= g('ARTIST'); out.albumArtist ??= g('ALBUMARTIST') ?? g('ALBUM ARTIST');
  out.album ??= g('ALBUM'); out.genre ??= genreName(g('GENRE')); out.year ??= year(g('DATE') ?? g('YEAR') ?? g('ORIGINALDATE'));
  out.trackNo ??= num(g('TRACKNUMBER')); out.discNo ??= num(g('DISCNUMBER'));
  out.rgTrackDb ??= gainDb(g('REPLAYGAIN_TRACK_GAIN')); out.rgAlbumDb ??= gainDb(g('REPLAYGAIN_ALBUM_GAIN'));
  out.lyrics ??= g('LYRICS') ?? g('UNSYNCEDLYRICS') ?? g('UNSYNCED LYRICS');
}
function vorbisComments(b, o, littleEndian = true) {
  const r32 = (p) => (littleEndian ? le32(b, p) : be32(b, p));
  const kv = {};
  try {
    const vlen = r32(o); o += 4 + vlen;
    const n = r32(o); o += 4;
    for (let i = 0; i < n && o + 4 <= b.length; i++) {
      const len = r32(o); o += 4;
      const s = td8.decode(b.subarray(o, o + len)); o += len;
      const eq = s.indexOf('=');
      if (eq > 0) (kv[s.slice(0, eq).toUpperCase()] ??= []).push(s.slice(eq + 1));
    }
  } catch { /* truncated */ }
  return kv;
}
/** FLAC PICTURE block (also used base64-encoded inside Ogg comments). */
function flacPicture(b) {
  let o = 4;
  const ml = be32(b, o); o += 4; const mime = str(b, o, ml); o += ml;
  const dl = be32(b, o); o += 4 + dl + 16;
  const len = be32(b, o); o += 4;
  return { type: be32(b, 0), mime: mime || 'image/jpeg', data: b.slice(o, o + len) };
}
const better = (cur, pic) => !cur || (pic.type === 3 && cur.type !== 3);

// ---------------------------------------------------------------- ID3v2 + MPEG audio
function decodeText(b, enc) {
  if (!b.length) return '';
  let s;
  if (enc === 0) s = tdL1.decode(b);
  else if (enc === 1) { if (b[0] === 0xfe && b[1] === 0xff) s = td16be.decode(b.subarray(2)); else s = td16le.decode(b[0] === 0xff && b[1] === 0xfe ? b.subarray(2) : b); }
  else if (enc === 2) s = td16be.decode(b);
  else s = td8.decode(b);
  return s.replace(/\0+$/, '');
}
/** index just after a terminator for the given encoding (1 or 2 zero bytes) */
function termEnd(b, from, enc) {
  if (enc === 1 || enc === 2) { for (let i = from; i + 1 < b.length; i += 2) if (b[i] === 0 && b[i + 1] === 0) return i + 2; return b.length; }
  const i = b.indexOf(0, from); return i < 0 ? b.length : i + 1;
}
const unsync = (b) => { const o = []; for (let i = 0; i < b.length; i++) { o.push(b[i]); if (b[i] === 0xff && b[i + 1] === 0) i++; } return Uint8Array.from(o); };

/** ID3v2 at `base` (0 for MP3; inside a chunk for AIFF / DSF / DFF). Returns the offset just after the tag. */
async function readId3(f, out, base = 0) {
  const h = await slice(f, base, base + 10);
  if (str(h, 0, 3) !== 'ID3') return base;
  const ver = h[3], flags = h[5], size = syncsafe(h, 6) + 10 + (flags & 0x10 ? 10 : 0);
  let b = (await slice(f, base + 10, base + size));
  if (ver < 4 && flags & 0x80) b = unsync(b);
  let o = 0;
  if (flags & 0x40) o += ver === 4 ? syncsafe(b, 0) : be32(b, 0) + 4;
  const idLen = ver === 2 ? 3 : 4, hdr = ver === 2 ? 6 : 10;
  const frames = {};
  while (o + hdr <= b.length) {
    const id = str(b, o, idLen);
    if (!/^[A-Z0-9]{3,4}$/.test(id)) break;
    let len = ver === 2 ? (b[o + 3] << 16) | (b[o + 4] << 8) | b[o + 5] : ver === 4 ? syncsafe(b, o + 4) : be32(b, o + 4);
    const fflags = ver === 2 ? 0 : be16(b, o + 8);
    let data = b.subarray(o + hdr, o + hdr + len);
    o += hdr + len;
    if (ver === 4 && fflags & 0x02) data = unsync(data);
    if (ver === 4 && fflags & 0x01) data = data.subarray(4); // data length indicator
    if (fflags & 0x0c && ver === 4) continue; // compressed/encrypted: skip
    (frames[id] ??= []).push(data);
  }
  const text = (...ids) => { for (const id of ids) { const d = frames[id]?.[0]; if (d) return decodeText(d.subarray(1), d[0]).split('\0')[0].trim() || null; } return null; };
  out.title ??= text('TIT2', 'TT2'); out.artist ??= text('TPE1', 'TP1'); out.albumArtist ??= text('TPE2', 'TP2');
  out.album ??= text('TALB', 'TAL'); out.genre ??= genreName(text('TCON', 'TCO'));
  out.year ??= year(text('TDRC', 'TYER', 'TYE', 'TDOR', 'TORY'));
  out.trackNo ??= num(text('TRCK', 'TRK')); out.discNo ??= num(text('TPOS', 'TPA'));
  const tlen = num(text('TLEN', 'TLE')); if (tlen) out.durationMs ??= tlen;
  for (const d of frames.TXXX ?? frames.TXX ?? []) {
    const enc = d[0], e = termEnd(d, 1, enc);
    const desc = decodeText(d.subarray(1, e), enc).toUpperCase(), val = decodeText(d.subarray(e), enc);
    if (desc === 'REPLAYGAIN_TRACK_GAIN') out.rgTrackDb ??= gainDb(val);
    if (desc === 'REPLAYGAIN_ALBUM_GAIN') out.rgAlbumDb ??= gainDb(val);
  }
  for (const d of frames.USLT ?? frames.ULT ?? []) { const enc = d[0], e = termEnd(d, 4, enc); const t = decodeText(d.subarray(e), enc).trim(); if (t) { out.lyrics ??= t; break; } }
  for (const d of frames.APIC ?? []) {
    const enc = d[0], me = d.indexOf(0, 1), mime = str(d, 1, me - 1), type = d[me + 1], e = termEnd(d, me + 2, enc);
    const pic = { type, mime: /^image\//.test(mime) ? mime : mime === 'PNG' ? 'image/png' : 'image/jpeg', data: d.slice(e) };
    if (better(out.picture, pic)) out.picture = pic;
  }
  for (const d of frames.PIC ?? []) {
    const enc = d[0], fmt = str(d, 1, 3), type = d[4], e = termEnd(d, 5, enc);
    const pic = { type, mime: fmt.toUpperCase() === 'PNG' ? 'image/png' : 'image/jpeg', data: d.slice(e) };
    if (better(out.picture, pic)) out.picture = pic;
  }
  return base + size;
}

const BR = { 1: [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320], 2: [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160] };
const SR = { 3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000] };
async function readMpeg(f, start, out) {
  const b = await slice(f, start, start + 64 * 1024);
  for (let i = 0; i + 4 < b.length; i++) {
    if (b[i] !== 0xff || (b[i + 1] & 0xe0) !== 0xe0) continue;
    const ver = (b[i + 1] >> 3) & 3, layer = (b[i + 1] >> 1) & 3, bri = b[i + 2] >> 4, sri = (b[i + 2] >> 2) & 3, mode = b[i + 3] >> 6;
    if (ver === 1 || layer !== 1 || bri === 0 || bri === 15 || sri === 3) continue; // Layer III only
    const sr = SR[ver][sri], kbps = BR[ver === 3 ? 1 : 2][bri], spf = ver === 3 ? 1152 : 576;
    out.codec = 'MP3'; out.sampleRate = sr; out.channels = mode === 3 ? 1 : 2; out.lossless = false;
    const side = ver === 3 ? (mode === 3 ? 17 : 32) : (mode === 3 ? 9 : 17);
    const x = i + 4 + side, tag = str(b, x, 4);
    let frames = null;
    if ((tag === 'Xing' || tag === 'Info') && b[x + 7] & 1) frames = be32(b, x + 8);
    else if (str(b, i + 36, 4) === 'VBRI') frames = be32(b, i + 36 + 14);
    if (frames) { const ms = frames * spf / sr * 1000; out.durationMs ??= Math.round(ms); out.bitrate = Math.round((f.size - start) * 8 / (ms / 1000)); }
    else { out.bitrate = kbps * 1000; out.durationMs ??= Math.round((f.size - start - i) * 8 / (kbps * 1000) * 1000); }
    return;
  }
}
async function readId3v1(f, out) {
  if (f.size < 128) return;
  const b = await slice(f, f.size - 128, f.size);
  if (str(b, 0, 3) !== 'TAG') return;
  const s = (a, n) => tdL1.decode(b.subarray(a, a + n)).replace(/\0.*$/, '').trim() || null;
  out.title ??= s(3, 30); out.artist ??= s(33, 30); out.album ??= s(63, 30); out.year ??= year(s(93, 4));
  if (b[125] === 0 && b[126]) out.trackNo ??= b[126];
  if (b[127] < GENRES.length) out.genre ??= GENRES[b[127]];
}

// ---------------------------------------------------------------- FLAC
async function readFlac(f, start, out) {
  let o = start + 4;
  out.codec = 'FLAC'; out.lossless = true;
  for (let n = 0; n < 64 && o + 4 <= f.size; n++) {
    const h = await slice(f, o, o + 4); const last = h[0] & 0x80, type = h[0] & 0x7f, len = (h[1] << 16) | (h[2] << 8) | h[3];
    o += 4;
    if (type === 0 || type === 4 || type === 6) {
      const b = await slice(f, o, o + len);
      if (type === 0) {
        out.sampleRate = (b[10] << 12) | (b[11] << 4) | (b[12] >> 4); out.channels = ((b[12] >> 1) & 7) + 1;
        out.bitDepth = (((b[12] & 1) << 4) | (b[13] >> 4)) + 1;
        const total = (b[13] & 0x0f) * 2 ** 32 + be32(b, 14);
        if (total && out.sampleRate) out.durationMs = Math.round(total / out.sampleRate * 1000);
      } else if (type === 4) applyComments(out, vorbisComments(b, 0));
      else { const pic = flacPicture(b); if (better(out.picture, pic)) out.picture = pic; }
    }
    o += len;
    if (last) break;
  }
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- Ogg (Vorbis / Opus)
async function readOgg(f, out) {
  const b = await slice(f, 0, 512 * 1024);
  // reassemble the first three packets from the pages
  const packets = []; let cur = [], o = 0;
  while (o + 27 <= b.length && packets.length < 3 && str(b, o, 4) === 'OggS') {
    const nseg = b[o + 26]; let p = o + 27 + nseg;
    for (let i = 0; i < nseg; i++) {
      const l = b[o + 27 + i]; cur.push(b.subarray(p, p + l)); p += l;
      if (l < 255) { const tot = cur.reduce((s, x) => s + x.length, 0), pk = new Uint8Array(tot); let q = 0; for (const x of cur) { pk.set(x, q); q += x.length; } packets.push(pk); cur = []; }
    }
    o = p;
  }
  const [id, com] = packets;
  if (!id) return;
  let preskip = 0, rate = 48000;
  if (str(id, 0, 8) === 'OpusHead') { out.codec = 'OPUS'; preskip = id[10] | (id[11] << 8); out.channels = id[9]; out.sampleRate = 48000; }
  else if (str(id, 1, 6) === 'vorbis') { out.codec = 'VORBIS'; out.channels = id[11]; rate = out.sampleRate = le32(id, 12); }
  else if (str(id, 0, 5) === '\x7fFLAC') { out.codec = 'FLAC'; out.lossless = true; }
  out.lossless ??= false;
  if (com) {
    const kv = str(com, 0, 8) === 'OpusTags' ? vorbisComments(com, 8) : str(com, 1, 6) === 'vorbis' ? vorbisComments(com, 7) : {};
    applyComments(out, kv);
    const mb = kv.METADATA_BLOCK_PICTURE?.[0];
    if (mb) try { const raw = Uint8Array.from(atob(mb), (c) => c.charCodeAt(0)); out.picture = flacPicture(raw); } catch { /* bad base64 */ }
  }
  const tail = await slice(f, f.size - 64 * 1024, f.size);
  for (let i = tail.length - 27; i >= 0; i--) {
    if (tail[i] === 0x4f && str(tail, i, 4) === 'OggS') {
      const g = le32(tail, i + 6) + le32(tail, i + 10) * 2 ** 32;
      if (g > 0) out.durationMs = Math.round(Math.max(0, g - preskip) / rate * 1000);
      break;
    }
  }
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- MP4 / M4A
async function readMp4(f, out) {
  // find moov among the top-level boxes (it may sit at the end of the file)
  let o = 0, moov = null;
  while (o + 8 <= f.size) {
    const h = await slice(f, o, o + 16);
    let size = be32(h, 0); const type = str(h, 4, 4);
    if (size === 1) size = be32(h, 8) * 2 ** 32 + be32(h, 12); else if (size === 0) size = f.size - o;
    if (size < 8) break;
    if (type === 'moov') { moov = await slice(f, o, o + Math.min(size, 16 * 1024 * 1024)); break; }
    o += size;
  }
  if (!moov) return;
  const kids = (b, a, e) => { const r = []; while (a + 8 <= e) { const s = be32(b, a), t = str(b, a + 4, 4); if (s < 8) break; r.push({ t, a, e: Math.min(a + s, e) }); a += s; } return r; };
  const find = (b, a, e, path) => { let k = null; for (const t of path) { k = kids(b, a, e).find((x) => x.t === t); if (!k) return null; a = k.a + 8 + (t === 'meta' ? 4 : 0); e = k.e; } return k; };
  const mvhd = find(moov, 8, moov.length, ['mvhd']);
  if (mvhd) { const v = moov[mvhd.a + 8]; const ts = be32(moov, mvhd.a + (v ? 28 : 20)); const dur = v ? be32(moov, mvhd.a + 32) * 2 ** 32 + be32(moov, mvhd.a + 36) : be32(moov, mvhd.a + 24); if (ts) out.durationMs = Math.round(dur / ts * 1000); }
  // codec from the first audio sample entry
  for (const trak of kids(moov, 8, moov.length).filter((k) => k.t === 'trak')) {
    const stsd = find(moov, trak.a + 8, trak.e, ['mdia', 'minf', 'stbl', 'stsd']);
    if (!stsd) continue;
    const entry = stsd.a + 16, fmt = str(moov, entry + 4, 4), entryEnd = Math.min(stsd.e, entry + be32(moov, entry));
    if (fmt === 'mp4a' || fmt === 'alac' || fmt === 'fLaC' || fmt === 'Opus') {
      out.codec = { alac: 'ALAC', fLaC: 'FLAC', Opus: 'OPUS' }[fmt] ?? 'AAC'; out.lossless = fmt === 'alac' || fmt === 'fLaC';
      out.channels = be16(moov, entry + 24); out.bitDepth = out.lossless ? be16(moov, entry + 26) : undefined; out.sampleRate = be16(moov, entry + 32);
      // ALAC keeps the true values in its magic cookie: the sample entry's 16.16 rate can't hold 88.2 kHz and up
      if (fmt === 'alac') for (let c = entry + 36; c + 36 <= entryEnd; c++) {
        if (str(moov, c + 4, 4) !== 'alac' || be32(moov, c) < 36) continue;
        out.bitDepth = moov[c + 17]; out.channels = moov[c + 21]; out.sampleRate = be32(moov, c + 32) || out.sampleRate;
        break;
      }
      break;
    }
  }
  const ilst = find(moov, 8, moov.length, ['udta', 'meta', 'ilst']);
  if (ilst) {
    const kv = {};
    for (const it of kids(moov, ilst.a + 8, ilst.e)) {
      const sub = kids(moov, it.a + 8, it.e);
      const data = sub.find((x) => x.t === 'data'); if (!data) continue;
      const payload = moov.subarray(data.a + 16, data.e), dtype = be32(moov, data.a + 8) & 0xffffff;
      const s = () => td8.decode(payload);
      switch (it.t) {
        case '\xa9nam': out.title ??= s(); break; case '\xa9ART': out.artist ??= s(); break; case 'aART': out.albumArtist ??= s(); break;
        case '\xa9alb': out.album ??= s(); break; case '\xa9day': out.year ??= year(s()); break;
        case '\xa9gen': out.genre ??= genreName(s()); break; case 'gnre': out.genre ??= GENRES[be16(payload, 0) - 1] ?? null; break;
        case 'trkn': out.trackNo ??= be16(payload, 2) || null; break; case 'disk': out.discNo ??= be16(payload, 2) || null; break;
        case '\xa9lyr': out.lyrics ??= s(); break;
        case 'covr': if (!out.picture) out.picture = { type: 3, mime: dtype === 14 ? 'image/png' : 'image/jpeg', data: payload.slice() }; break;
        case '----': { const name = sub.find((x) => x.t === 'name'); if (name) (kv[td8.decode(moov.subarray(name.a + 12, name.e)).toUpperCase()] ??= []).push(s()); }
      }
    }
    applyComments(out, kv);
  }
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- WAV
// Tags live in a LIST/INFO chunk (Windows, most editors) or an "id3 " chunk (foobar2000, Mp3tag), often after the audio.
const INFO_KEYS = { INAM: 'title', IART: 'artist', IPRD: 'album', IGNR: 'genre', ICRD: 'year', ITRK: 'trackNo', IPRT: 'trackNo' };
const tdStrict = new TextDecoder('utf-8', { fatal: true });
const infoText = (b) => { let t; try { t = tdStrict.decode(b); } catch { t = tdL1.decode(b); } return t.replace(/ .*$/s, '').trim() || null; };
function readInfo(b, out) {
  for (let o = 4; o + 8 <= b.length;) {
    const id = str(b, o, 4), len = le32(b, o + 4), k = INFO_KEYS[id];
    if (k) {
      const v = infoText(b.subarray(o + 8, o + 8 + len));
      if (v) { if (k === 'year') out.year ??= year(v); else if (k === 'trackNo') out.trackNo ??= num(v); else if (k === 'genre') out.genre ??= genreName(v); else out[k] ??= v; }
    }
    o += 8 + len + (len & 1);
  }
}
async function readWav(f, out) {
  let o = 12, byteRate = 0;
  out.codec = 'WAV'; out.lossless = true;
  for (let n = 0; n < 64 && o + 8 <= f.size; n++) {
    const c = await slice(f, o, o + 8), id = str(c, 0, 4), len = le32(c, 4);
    if (id === 'fmt ') {
      const b = await slice(f, o + 8, o + 8 + Math.min(len, 64));
      out.channels = b[2] | (b[3] << 8); out.sampleRate = le32(b, 4); byteRate = le32(b, 8); out.bitDepth = b[14] | (b[15] << 8);
    } else if (id === 'data') { if (byteRate) out.durationMs = Math.round(Math.min(len, f.size - o - 8) / byteRate * 1000); }
    else if (id === 'LIST' && len <= 1024 * 1024) { const b = await slice(f, o + 8, o + 8 + len); if (str(b, 0, 4) === 'INFO') readInfo(b, out); }
    else if (id === 'id3 ' || id === 'ID3 ') await readId3(f, out, o + 8);
    if (len === 0xffffffff) break; // streamed / RF64 placeholder: nothing reliable after it
    o += 8 + len + (len & 1);
  }
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- APEv2 (WavPack, Monkey's Audio, some MP3s)
const sniffImage = (d) => (d[0] === 0x89 && d[1] === 0x50 ? 'image/png' : d[0] === 0x52 && d[1] === 0x49 ? 'image/webp' : 'image/jpeg');
async function readApeTag(f, out) {
  let end = f.size;
  if (end < 64) return;
  let foot = await slice(f, end - 32, end);
  if (str(foot, 0, 8) !== 'APETAGEX' && str(await slice(f, end - 128, end - 125), 0, 3) === 'TAG') { end -= 128; foot = await slice(f, end - 32, end); }
  if (str(foot, 0, 8) !== 'APETAGEX') return;
  const size = le32(foot, 12), count = le32(foot, 16);
  if (size < 32 || size > end || size > 32 * 1024 * 1024) return;
  const b = await slice(f, end - size, end - 32);
  const kv = {};
  let o = 0;
  for (let i = 0; i < count && o + 9 <= b.length; i++) {
    const len = le32(b, o), fl = le32(b, o + 4); o += 8;
    const ke = b.indexOf(0, o); if (ke < 0) break;
    const key = str(b, o, ke - o).toUpperCase(); o = ke + 1;
    const val = b.subarray(o, o + len); o += len;
    if (((fl >> 1) & 3) === 1) { // binary: "Cover Art (Front)" = file name \0 image
      if (key.startsWith('COVER ART')) { const z = val.indexOf(0); const data = val.slice(z + 1); const pic = { type: key.includes('FRONT') ? 3 : 0, mime: sniffImage(data), data }; if (data.length && better(out.picture, pic)) out.picture = pic; }
    } else (kv[key] ??= []).push(td8.decode(val).split('\0')[0]);
  }
  for (const [a, b2] of [['TRACK', 'TRACKNUMBER'], ['DISC', 'DISCNUMBER'], ['UNSYNCED LYRICS', 'LYRICS']]) if (kv[a] && !kv[b2]) kv[b2] = kv[a];
  applyComments(out, kv);
}

// ---------------------------------------------------------------- AIFF / AIFC (big-endian PCM; tags in an "ID3 " chunk)
const ext80 = (b, o) => { const e = ((b[o] & 0x7f) << 8) | b[o + 1]; const m = be32(b, o + 2) * 2 ** 32 + be32(b, o + 6); return e || m ? m * 2 ** (e - 16383 - 63) : 0; };
const AIFC_LOSSY = /^(ulaw|ULAW|alaw|ALAW|ima4|MAC3|MAC6|GSM |Qclp|QDMC|QDM2|mp3 )$/;
async function readAiff(f, out) {
  const aifc = str(await slice(f, 8, 12), 0, 4) === 'AIFC';
  out.codec = 'AIFF'; out.lossless = true;
  let o = 12, frames = 0;
  for (let n = 0; n < 64 && o + 8 <= f.size; n++) {
    const c = await slice(f, o, o + 8), id = str(c, 0, 4), len = be32(c, 4);
    if (id === 'COMM') {
      const b = await slice(f, o + 8, o + 8 + Math.min(len, 64));
      out.channels = be16(b, 0); frames = be32(b, 2); out.bitDepth = be16(b, 6); out.sampleRate = Math.round(ext80(b, 8));
      if (aifc && b.length >= 22) { const comp = str(b, 18, 4); if (AIFC_LOSSY.test(comp)) { out.lossless = false; out.codec = 'AIFC'; } }
    } else if (id === 'ID3 ' || id === 'id3 ') await readId3(f, out, o + 8);
    else if (id === 'NAME' || id === 'AUTH') { const t = td8.decode(await slice(f, o + 8, o + 8 + Math.min(len, 512))).replace(/\0.*$/s, '').trim(); if (t) id === 'NAME' ? (out.title ??= t) : (out.artist ??= t); }
    o += 8 + len + (len & 1);
  }
  if (frames && out.sampleRate) out.durationMs = Math.round(frames / out.sampleRate * 1000);
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- WavPack
const WV_RATES = [6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000, 64000, 88200, 96000, 192000];
async function readWavPack(f, start, out) {
  const b = await slice(f, start, start + 64 * 1024);
  const flags = le32(b, 24), blockSize = le32(b, 4) + 8;
  out.codec = 'WAVPACK'; out.lossless = !(flags & 8);
  out.channels = flags & 4 ? 1 : 2;
  out.bitDepth = flags & 0x80 ? 32 : ((flags & 3) + 1) * 8 - ((flags >>> 13) & 0x1f);
  let rate = WV_RATES[(flags >>> 23) & 0xf];
  // metadata sub-blocks: ID_SAMPLE_RATE (0x27) for odd rates, ID_CHANNEL_INFO (0x0d) for > 2 channels
  for (let o = 32, n = 0; o + 2 <= Math.min(b.length, blockSize) && n < 64; n++) {
    const id = b[o], large = id & 0x80, words = large ? b[o + 1] | (b[o + 2] << 8) | (b[o + 3] << 16) : b[o + 1];
    const d = o + (large ? 4 : 2), len = words * 2 - (id & 0x40 ? 1 : 0);
    if ((id & 0x3f) === 0x27 && len >= 3) rate = b[d] | (b[d + 1] << 8) | (b[d + 2] << 16);
    if ((id & 0x3f) === 0x0d && len >= 1) out.channels = b[d];
    o = d + words * 2;
  }
  if (flags & 0x80000000) { out.codec = 'DSD'; out.bitDepth = 1; rate *= 8; } // DSD stored in WavPack
  out.sampleRate = rate;
  const total = le32(b, 12) === 0xffffffff ? 0 : le32(b, 12) + (le16(b, 8) >= 0x410 ? b[11] * 2 ** 32 : 0);
  if (total && rate) out.durationMs = Math.round(total / (flags & 0x80000000 ? rate / 8 : rate) * 1000);
  if (out.codec === 'DSD') out.codec = dsdName(rate);
  await readApeTag(f, out);
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- Monkey's Audio (.ape)
async function readMonkeys(f, start, out) {
  const b = await slice(f, start, start + 64);
  const ver = le16(b, 4);
  let bits, ch, rate, bpf, frames, last;
  if (ver >= 3980) {
    const h = await slice(f, start + le32(b, 8), start + le32(b, 8) + 24);
    bpf = le32(h, 4); last = le32(h, 8); frames = le32(h, 12); bits = le16(h, 16); ch = le16(h, 18); rate = le32(h, 20);
  } else {
    const level = le16(b, 6), fl = le16(b, 8);
    ch = le16(b, 10); rate = le32(b, 12); frames = le32(b, 24); last = le32(b, 28);
    bits = fl & 1 ? 8 : fl & 8 ? 24 : 16;
    bpf = ver >= 3950 ? 73728 * 4 : ver >= 3900 || (ver >= 3800 && level === 4000) ? 73728 : 9216;
  }
  out.codec = 'APE'; out.lossless = true; out.bitDepth = bits; out.channels = ch; out.sampleRate = rate;
  if (frames && rate) out.durationMs = Math.round(((frames - 1) * bpf + last) / rate * 1000);
  await readApeTag(f, out);
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- DSD: DSF and DSDIFF
const dsdName = (rate) => `DSD${Math.round(rate / 44100)}`; // 2.8224 MHz → DSD64
async function readDsf(f, out) {
  const b = await slice(f, 0, 92);
  const meta = le64(b, 20), ch = le32(b, 52), rate = le32(b, 56), count = le64(b, 64);
  out.codec = dsdName(rate); out.lossless = true; out.bitDepth = 1; out.sampleRate = rate; out.channels = ch;
  if (rate) out.durationMs = Math.round(count / rate * 1000);
  out.bitrate = rate * ch;
  if (meta > 0 && meta < f.size) await readId3(f, out, meta);
}
async function readDff(f, out) {
  let o = 16, rate = 0, ch = 0, data = 0, dst = null;
  out.lossless = true; out.bitDepth = 1;
  for (let n = 0; n < 64 && o + 12 <= f.size; n++) {
    const h = await slice(f, o, o + 12), id = str(h, 0, 4), len = be64(h, 4), body = o + 12;
    if (id === 'PROP') {
      const p = await slice(f, body, body + Math.min(len, 64 * 1024));
      for (let q = 4; q + 12 <= p.length;) {
        const sid = str(p, q, 4), sl = be64(p, q + 4), d = q + 12;
        if (sid === 'FS  ') rate = be32(p, d);
        if (sid === 'CHNL') ch = be16(p, d);
        q = d + sl + (sl % 2);
      }
    } else if (id === 'DSD ') data = len;
    else if (id === 'DST ') { const fr = await slice(f, body, body + 18); if (str(fr, 0, 4) === 'FRTE') dst = be32(fr, 12) / (be16(fr, 16) || 75); }
    else if (id === 'ID3 ' || id === 'id3 ') await readId3(f, out, body);
    else if (id === 'DIIN') {
      const p = await slice(f, body, body + Math.min(len, 16 * 1024));
      for (let q = 0; q + 12 <= p.length;) {
        const sid = str(p, q, 4), sl = be64(p, q + 4), d = q + 12;
        const text = () => td8.decode(p.subarray(d + 4, d + 4 + be32(p, d))).trim() || null;
        if (sid === 'DITI') out.title ??= text();
        if (sid === 'DIAR') out.artist ??= text();
        q = d + sl + (sl % 2);
      }
    }
    o = body + len + (len % 2);
  }
  out.codec = dsdName(rate); out.sampleRate = rate; out.channels = ch;
  if (data && rate && ch) out.durationMs = Math.round(data * 8 / ch / rate * 1000);
  else if (dst) out.durationMs = Math.round(dst * 1000);
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
}

// ---------------------------------------------------------------- WebM / Matroska audio (what the PC app downloads from YouTube)
const MKV_MASTER = new Set([0x18538067, 0x1549a966, 0x1654ae6b, 0xae, 0xe1, 0x1254c367, 0x7373, 0x67c8]);
const MKV_CODECS = { A_OPUS: 'OPUS', A_VORBIS: 'VORBIS', A_FLAC: 'FLAC', A_ALAC: 'ALAC', A_AAC: 'AAC', 'A_MPEG/L3': 'MP3', A_AC3: 'AC3', A_EAC3: 'EAC3', A_DTS: 'DTS', A_TRUEHD: 'TRUEHD', 'A_PCM/INT/LIT': 'PCM', 'A_PCM/INT/BIG': 'PCM', 'A_PCM/FLOAT/IEEE': 'PCM' };
async function readMkv(f, out) {
  const b = await slice(f, 0, 512 * 1024);
  const vint = (o, keep) => { const l = Math.clz32(b[o]) - 23; if (l < 1 || l > 8) return null; let v = keep ? b[o] : b[o] & (0xff >> l); for (let i = 1; i < l; i++) v = v * 256 + b[o + i]; return [v, l]; };
  let scale = 1e6, dur = 0, name = null; const kv = {};
  const walk = (o, end, depth) => {
    while (o < end && o < b.length - 2 && depth < 8) {
      const id = vint(o, true); if (!id) return; o += id[1];
      const sz = vint(o, false); if (!sz) return; o += sz[1];
      const [eid] = id, size = sz[0], e = Math.min(o + size, b.length);
      if (eid === 0x1f43b675) return; // first Cluster: the headers are behind us
      if (MKV_MASTER.has(eid)) walk(o, e, depth + 1);
      else {
        const d = b.subarray(o, e), uint = () => d.reduce((s, x) => s * 256 + x, 0), flt = () => (d.length === 4 ? new DataView(d.buffer, d.byteOffset, 4).getFloat32(0) : d.length === 8 ? new DataView(d.buffer, d.byteOffset, 8).getFloat64(0) : 0);
        if (eid === 0x2ad7b1) scale = uint();
        else if (eid === 0x4489) dur = flt();
        else if (eid === 0x86 && !out.codec) { const c = str(d, 0, d.length).replace(/\0.*$/s, ''); out.codec = MKV_CODECS[c] ?? MKV_CODECS[c.split('/')[0]] ?? c.replace(/^A_/, ''); out.lossless = /^(FLAC|ALAC|PCM|TRUEHD)$/.test(out.codec); }
        else if (eid === 0xb5) out.sampleRate ??= Math.round(flt());
        else if (eid === 0x9f) out.channels ??= uint();
        else if (eid === 0x6264) out.bitDepth ??= uint();
        else if (eid === 0x45a3) name = td8.decode(d).toUpperCase();
        else if (eid === 0x4487 && name) (kv[name] ??= []).push(td8.decode(d));
      }
      o += size;
    }
  };
  walk(0, b.length, 0);
  if (kv.DATE_RELEASED && !kv.DATE) kv.DATE = kv.DATE_RELEASED;
  if (kv.PART_NUMBER && !kv.TRACKNUMBER) kv.TRACKNUMBER = kv.PART_NUMBER;
  applyComments(out, kv);
  if (dur) out.durationMs = Math.round(dur * scale / 1e6);
  if (out.durationMs) out.bitrate = Math.round(f.size * 8 / (out.durationMs / 1000));
  if (!out.lossless) out.bitDepth = undefined;
}

/** Read everything we know about a file. Never throws: falls back to what the file name says. */
export async function readTags(file) {
  const out = {};
  try {
    const head = await slice(file, 0, 12);
    const magic = str(head, 0, 4);
    if (magic === 'fLaC') await readFlac(file, 0, out);
    else if (magic === 'OggS') await readOgg(file, out);
    else if (str(head, 4, 4) === 'ftyp') await readMp4(file, out);
    else if (magic === 'RIFF' && str(head, 8, 4) === 'WAVE') await readWav(file, out);
    else if (magic === 'FORM' && /^AIF[FC]$/.test(str(head, 8, 4))) await readAiff(file, out);
    else if (magic === 'DSD ') await readDsf(file, out);
    else if (magic === 'FRM8') await readDff(file, out);
    else if (be32(head, 0) === 0x1a45dfa3) await readMkv(file, out);
    else {
      const end = await readId3(file, out);
      const after = str(await slice(file, end, end + 4), 0, 4);
      if (after === 'fLaC') await readFlac(file, end, out);
      else if (after === 'wvpk') await readWavPack(file, end, out);
      else if (after === 'MAC ') await readMonkeys(file, end, out);
      else { await readMpeg(file, end, out); if (!out.title) await readId3v1(file, out); }
    }
  } catch (e) { console.warn('tags', file.name, e); }
  for (const k of Object.keys(out)) if (typeof out[k] === 'string') out[k] = out[k].replace(/\0/g, '').trim() || null;
  return out;
}
