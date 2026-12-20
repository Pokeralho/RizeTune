//! High-quality formats the webview can't play (RizeTune Local, PC).
//!
//! WebView2 / WebKitGTK play MP3, AAC, FLAC (up to 24-bit / 192 kHz), Ogg/Opus and WAV by themselves. These don't:
//!  • ALAC (Apple Lossless, inside .m4a), AIFF / AIFC  → symphonia,
//!  • WavPack (.wv, lossless)                          → wavicle,
//!  • Monkey's Audio (.ape)                           → ape-decoder,
//!  • DSD (.dsf / .dff, uncompressed)                  → our own 1-bit → PCM filter (below).
//! They are decoded here and served to the player through the local stream proxy (stream.rs) as a plain PCM WAV
//! stream. WAV maps bytes to time exactly, so the proxy answers any byte range: a seek in the player becomes
//! "Range: bytes=N-", which we turn into "seek the decoder to frame (N - header) / block_align" and decode from
//! there. Nothing is transcoded ahead of time and nothing is cached: playback starts after the first packet
//! (milliseconds), seeking costs at most one codec frame of decoding, and the CPU stops when the player stops
//! reading (the socket blocks).

use std::fs::File;
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::net::TcpStream;
use std::path::Path;

/// The PCM a source produces: always `bits` 16 / 24 / 32 on output.
#[derive(Clone, Debug)]
pub(crate) struct Spec {
    pub rate: u32,
    pub channels: u16,
    pub bits: u16,
    /// Total frames (samples per channel). The WAV header promises exactly this many.
    pub frames: u64,
}

impl Spec {
    /// Header fields come from the file: a zero rate or channel count would divide by zero later (layout, seeking),
    /// and absurd values overflow the WAV header's u32 byte rate.
    fn checked(self) -> Result<Self, String> {
        if self.rate == 0 || self.rate > 1_536_000 { return Err(format!("taxa de amostragem inválida ({})", self.rate)); }
        if self.channels == 0 || self.channels > 8 { return Err(format!("número de canais não suportado ({})", self.channels)); }
        Ok(self)
    }
}

/// A decoder that can start anywhere. Samples are interleaved, full-scale i32 (MSB aligned).
pub(crate) trait Pcm: Send {
    fn spec(&self) -> &Spec;
    /// Position so the next `read` starts at a frame ≤ `frame`; returns that frame.
    fn seek(&mut self, frame: u64) -> Result<u64, String>;
    /// Append the next chunk of samples; `false` at the end.
    fn read(&mut self, out: &mut Vec<i32>) -> Result<bool, String>;
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Kind { Symphonia, WavPack, Ape, Dsf, Dff }

/// Output depth for a source depth: 8/16 → 16, ≤ 24 (and float) → 24, 32-bit integer → 32.
fn out_bits(src: u32, float: bool) -> u16 {
    if float { 24 } else if src <= 16 { 16 } else if src <= 24 { 24 } else { 32 }
}

/// A bug in a decoder crate on a damaged file must cost one song, not the app: every entry point that runs
/// third-party parsing goes through here (the release profile unwinds for this reason).
pub(crate) fn contained<T>(what: &str, f: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).unwrap_or_else(|_| Err(format!("{what}: arquivo danificado")))
}

/// Does this file need decoding (and with what)? `None` → the webview plays it as it is.
pub(crate) fn kind(path: &Path) -> Option<Kind> {
    contained("probe", || Ok(probe(path))).ok().flatten()
}

fn probe(path: &Path) -> Option<Kind> {
    let mut f = File::open(path).ok()?;
    let mut h = [0u8; 12];
    let n = f.read(&mut h).ok()?;
    if n < 12 { return None; }
    let mut at = 0u64;
    // WavPack / Monkey's Audio files sometimes start with an ID3v2 tag
    if &h[..3] == b"ID3" {
        let size = ((h[6] as u64 & 0x7f) << 21) | ((h[7] as u64 & 0x7f) << 14) | ((h[8] as u64 & 0x7f) << 7) | (h[9] as u64 & 0x7f);
        at = 10 + size + if h[5] & 0x10 != 0 { 10 } else { 0 };
        f.seek(SeekFrom::Start(at)).ok()?;
        f.read_exact(&mut h).ok()?;
    }
    match &h[..4] {
        b"FORM" if at == 0 && (&h[8..12] == b"AIFF" || &h[8..12] == b"AIFC") => Some(Kind::Symphonia),
        b"wvpk" => Some(Kind::WavPack),
        b"MAC " => Some(Kind::Ape),
        b"DSD " if at == 0 => Some(Kind::Dsf),
        b"FRM8" if at == 0 => Some(Kind::Dff),
        // MP4 / M4A: only ALAC needs us (AAC plays natively)
        _ if at == 0 && &h[4..8] == b"ftyp" => sym::is_alac(path).then_some(Kind::Symphonia),
        _ => None,
    }
}

/// Open a decoder for a file `kind` said needs one.
pub(crate) fn open(path: &Path) -> Result<Box<dyn Pcm>, String> {
    let k = kind(path).ok_or("formato não suportado")?;
    contained("open", || match k {
        Kind::Symphonia => Ok(Box::new(sym::Sym::open(path)?) as Box<dyn Pcm>),
        Kind::WavPack => Ok(Box::new(wv::Wv::open(path)?)),
        Kind::Ape => Ok(Box::new(ape::Ape::open(path)?)),
        Kind::Dsf | Kind::Dff => Ok(Box::new(dsd::Dsd::open(path)?)),
    })
}

// ---------------------------------------------------------------- WAV stream
const PCM_GUID: [u8; 16] = [0x01, 0, 0, 0, 0, 0, 0x10, 0, 0x80, 0, 0, 0xaa, 0, 0x38, 0x9b, 0x71];

/// A WAV header for `data_len` bytes of PCM. 16-bit mono/stereo uses the classic PCM header; more bits or channels
/// use WAVE_FORMAT_EXTENSIBLE, as the spec asks (Chromium's demuxer reads both).
pub(crate) fn wav_header(s: &Spec, data_len: u32) -> Vec<u8> {
    let ext = s.channels > 2 || s.bits > 16;
    let fmt_len: u32 = if ext { 40 } else { 16 };
    let align = s.channels as u32 * s.bits as u32 / 8;
    let mut h = Vec::with_capacity(68);
    h.extend_from_slice(b"RIFF");
    h.extend_from_slice(&(4 + 8 + fmt_len + 8 + data_len).to_le_bytes());
    h.extend_from_slice(b"WAVEfmt ");
    h.extend_from_slice(&fmt_len.to_le_bytes());
    h.extend_from_slice(&(if ext { 0xfffeu16 } else { 1 }).to_le_bytes());
    h.extend_from_slice(&s.channels.to_le_bytes());
    h.extend_from_slice(&s.rate.to_le_bytes());
    h.extend_from_slice(&(s.rate * align).to_le_bytes());
    h.extend_from_slice(&(align as u16).to_le_bytes());
    h.extend_from_slice(&s.bits.to_le_bytes());
    if ext {
        let mask: u32 = match s.channels { 1 => 0x4, 2 => 0x3, 3 => 0x7, 4 => 0x33, 5 => 0x37, 6 => 0x3f, 7 => 0x70f, 8 => 0x63f, _ => 0 };
        h.extend_from_slice(&22u16.to_le_bytes());
        h.extend_from_slice(&s.bits.to_le_bytes());
        h.extend_from_slice(&mask.to_le_bytes());
        h.extend_from_slice(&PCM_GUID);
    }
    h.extend_from_slice(b"data");
    h.extend_from_slice(&data_len.to_le_bytes());
    h
}

/// Full-scale i32 samples → little-endian PCM at `bits`.
fn pack(src: &[i32], bits: u16, out: &mut Vec<u8>) {
    match bits {
        16 => for s in src { out.extend_from_slice(&((s >> 16) as i16).to_le_bytes()) },
        24 => for s in src { out.extend_from_slice(&(s >> 8).to_le_bytes()[..3]) },
        _ => for s in src { out.extend_from_slice(&s.to_le_bytes()) },
    }
}

/// The WAV stream's geometry for a source: (header, data length). Capped at what a RIFF size field can say (4 GB,
/// over an hour of 24-bit / 192 kHz stereo).
pub(crate) fn layout(s: &Spec) -> (Vec<u8>, u64) {
    let align = s.channels as u64 * s.bits as u64 / 8;
    let frames = s.frames.min((u32::MAX as u64 - 128) / align);
    let data = frames * align;
    (wav_header(s, data as u32), data)
}

/// Write bytes [a, b] of the WAV stream of `src` (already opened) to `w`.
pub(crate) fn write_range(src: &mut dyn Pcm, a: u64, b: u64, w: &mut dyn Write) -> io::Result<()> {
    let spec = src.spec().clone();
    let (header, data) = layout(&spec);
    let hl = header.len() as u64;
    let end = (b + 1).min(hl + data);
    let mut pos = a;
    if pos < hl {
        let e = end.min(hl);
        w.write_all(&header[pos as usize..e as usize])?;
        pos = e;
    }
    if pos >= end { return Ok(()); }
    let align = spec.channels as u64 * spec.bits as u64 / 8;
    let off = pos - hl;
    let frame = off / align;
    let mut skip_bytes = (off % align) as usize;
    let f0 = src.seek(frame).map_err(io::Error::other)?;
    let mut discard = ((frame - f0.min(frame)) * spec.channels as u64) as usize;
    let mut left = end - pos;
    let (mut buf, mut bytes) = (Vec::with_capacity(1 << 16), Vec::with_capacity(1 << 17));
    while left > 0 {
        buf.clear();
        let more = match src.read(&mut buf) {
            Ok(m) => m,
            Err(e) => { eprintln!("[decode] {e}"); false }
        };
        if !more && buf.is_empty() { break; }
        let mut s = &buf[..];
        if discard > 0 { let d = discard.min(s.len()); s = &s[d..]; discard -= d; }
        bytes.clear();
        pack(s, spec.bits, &mut bytes);
        let mut chunk = &bytes[..];
        if skip_bytes > 0 { let d = skip_bytes.min(chunk.len()); chunk = &chunk[d..]; skip_bytes -= d; }
        let n = (chunk.len() as u64).min(left) as usize;
        w.write_all(&chunk[..n])?;
        left -= n as u64;
        if !more { break; }
    }
    // a decoder that ends a little early (a damaged last frame): the promised length is filled with silence
    let zeros = [0u8; 8192];
    while left > 0 { let n = left.min(zeros.len() as u64) as usize; w.write_all(&zeros[..n])?; left -= n as u64; }
    Ok(())
}

/// Answer one proxy request for a decoded file: full Range support over the WAV stream.
pub(crate) fn serve(c: &mut TcpStream, path: &Path, range: Option<&str>, head: bool, cors: &str) -> io::Result<()> {
    let mut src = match open(path) {
        Ok(s) => s,
        Err(e) => {
            eprintln!("[decode] {}: {e}", path.display());
            return c.write_all(format!("HTTP/1.1 415 Unsupported Media Type\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes());
        }
    };
    let (header, data) = layout(src.spec());
    let size = header.len() as u64 + data;
    let Some((a, b, partial)) = crate::stream::byte_range(range, size) else {
        return c.write_all(format!("HTTP/1.1 416 Range Not Satisfiable\r\n{cors}Content-Range: bytes */{size}\r\nContent-Length: 0\r\n\r\n").as_bytes());
    };
    let n = b - a + 1;
    let status = if partial { format!("206 Partial Content\r\nContent-Range: bytes {a}-{b}/{size}") } else { "200 OK".to_string() };
    c.write_all(format!("HTTP/1.1 {status}\r\n{cors}Content-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Length: {n}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").as_bytes())?;
    if head { return Ok(()); }
    let mut w = BufWriter::with_capacity(1 << 16, c);
    write_range(src.as_mut(), a, b, &mut w)?;
    w.flush()
}

// ---------------------------------------------------------------- ALAC / AIFF (symphonia)
mod sym {
    use super::*;
    use symphonia::core::codecs::audio::well_known::CODEC_ID_ALAC;
    use symphonia::core::codecs::audio::{AudioDecoder, AudioDecoderOptions};
    use symphonia::core::codecs::CodecParameters;
    use symphonia::core::formats::probe::Hint;
    use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo, TrackType};
    use symphonia::core::io::MediaSourceStream;
    use symphonia::core::meta::MetadataOptions;
    use symphonia::core::units::{TimeBase, Timestamp};

    pub struct Sym { fmt: Box<dyn FormatReader>, dec: Box<dyn AudioDecoder>, track: u32, tb: Option<TimeBase>, spec: Spec, tmp: Vec<i32>, fresh: bool }

    fn reader(path: &Path) -> Result<Box<dyn FormatReader>, String> {
        let file = File::open(path).map_err(|e| e.to_string())?;
        let mss = MediaSourceStream::new(Box::new(file), Default::default());
        let mut hint = Hint::new();
        if let Some(x) = path.extension().and_then(|x| x.to_str()) { hint.with_extension(x); }
        symphonia::default::get_probe().probe(&hint, mss, FormatOptions::default(), MetadataOptions::default()).map_err(|e| e.to_string())
    }

    pub fn is_alac(path: &Path) -> bool {
        reader(path).ok().and_then(|r| r.default_track(TrackType::Audio).and_then(|t| match &t.codec_params {
            Some(CodecParameters::Audio(p)) => Some(p.codec == CODEC_ID_ALAC),
            _ => None,
        })).unwrap_or(false)
    }

    impl Sym {
        pub fn open(path: &Path) -> Result<Self, String> {
            let fmt = reader(path)?;
            let t = fmt.default_track(TrackType::Audio).ok_or("sem faixa de áudio")?;
            let Some(CodecParameters::Audio(p)) = &t.codec_params else { return Err("sem faixa de áudio".into()) };
            let dec = symphonia::default::get_codecs().make_audio_decoder(p, &AudioDecoderOptions::default()).map_err(|e| e.to_string())?;
            let rate = p.sample_rate.ok_or("taxa de amostragem desconhecida")?;
            let channels = u16::try_from(p.channels.as_ref().map(|c| c.count()).ok_or("canais desconhecidos")?).unwrap_or(0);
            use symphonia::core::audio::sample::SampleFormat as F;
            let float = matches!(p.sample_format, Some(F::F32 | F::F64));
            // MP4 leaves the depth to the ALAC magic cookie (byte 5)
            let cookie = p.extra_data.as_ref().filter(|_| p.codec == CODEC_ID_ALAC).and_then(|x| x.get(5).copied().map(u32::from));
            let depth = p.bits_per_sample.or(cookie).or(match p.sample_format { Some(F::S24 | F::U24) => Some(24), Some(F::S32 | F::U32) => Some(32), _ => None });
            let bits = out_bits(depth.unwrap_or(16), float);
            let tb = t.time_base;
            let frames = t.num_frames
                .or_else(|| Some(super::ts_to_frames(t.duration?.get() as i64, tb?, rate)))
                .ok_or("duração desconhecida")?;
            let spec = Spec { rate, channels, bits, frames }.checked()?;
            Ok(Sym { track: t.id, tb, spec, fmt, dec, tmp: Vec::new(), fresh: true })
        }
    }

    impl Pcm for Sym {
        fn spec(&self) -> &Spec { &self.spec }
        fn seek(&mut self, frame: u64) -> Result<u64, String> {
            if frame == 0 && self.fresh { return Ok(0); }
            self.fresh = false;
            let tb = self.tb.unwrap_or_else(|| TimeBase::try_from_recip(self.spec.rate).unwrap_or_default());
            let ts = super::frames_to_ts(frame, tb, self.spec.rate);
            let to = self.fmt.seek(SeekMode::Accurate, SeekTo::Timestamp { ts: Timestamp::new(ts), track_id: self.track }).map_err(|e| e.to_string())?;
            self.dec.reset();
            Ok(super::ts_to_frames(to.actual_ts.get(), tb, self.spec.rate).min(frame))
        }
        fn read(&mut self, out: &mut Vec<i32>) -> Result<bool, String> {
            self.fresh = false;
            loop {
                let Some(pkt) = self.fmt.next_packet().map_err(|e| e.to_string())? else { return Ok(false) };
                if pkt.track_id != self.track { continue; }
                match self.dec.decode(&pkt) {
                    Ok(buf) => {
                        buf.copy_to_vec_interleaved::<i32>(&mut self.tmp);
                        out.extend_from_slice(&self.tmp);
                        return Ok(true);
                    }
                    Err(symphonia::core::errors::Error::DecodeError(e)) => eprintln!("[decode] pacote ruim: {e}"), // skip it
                    Err(e) => return Err(e.to_string()),
                }
            }
        }
    }
}

fn frames_to_ts(frame: u64, tb: symphonia::core::units::TimeBase, rate: u32) -> i64 {
    // ts · numer/denom seconds = frame / rate
    (frame as u128 * tb.denom.get() as u128 / (rate as u128 * tb.numer.get() as u128)) as i64
}
fn ts_to_frames(ts: i64, tb: symphonia::core::units::TimeBase, rate: u32) -> u64 {
    (ts.max(0) as u128 * tb.numer.get() as u128 * rate as u128 / tb.denom.get() as u128) as u64
}

// ---------------------------------------------------------------- WavPack (wavicle)
mod wv {
    use super::*;

    /// Blocks are self-contained in WavPack: we index them once and decode one at a time.
    struct Blk { off: u64, len: usize, index: u64, samples: u32 }
    pub struct Wv { file: BufReader<File>, blocks: Vec<Blk>, next: usize, spec: Spec, float: bool, shift: u32, raw: Vec<u8> }

    fn decode(file: &mut BufReader<File>, b: &Blk, raw: &mut Vec<u8>) -> Result<wavicle::DecodedStream, String> {
        raw.resize(b.len, 0);
        file.seek(SeekFrom::Start(b.off)).map_err(|e| e.to_string())?;
        file.read_exact(raw).map_err(|e| e.to_string())?;
        wavicle::decode_stream(raw).map_err(|e| format!("WavPack: {e}"))
    }

    impl Wv {
        pub fn open(path: &Path) -> Result<Self, String> {
            let mut file = BufReader::new(File::open(path).map_err(|e| e.to_string())?);
            // the first block may sit after an ID3v2 tag or other junk: look for the magic in the first MB
            let mut head = Vec::with_capacity(1 << 20);
            (&mut file).take(1 << 20).read_to_end(&mut head).map_err(|e| e.to_string())?;
            let mut pos = head.windows(4).position(|w| w == b"wvpk").ok_or("WavPack: cabeçalho não encontrado")? as u64;
            let mut blocks = Vec::new();
            let mut h = [0u8; wavicle::block::HEADER_LEN];
            loop {
                if file.seek(SeekFrom::Start(pos)).is_err() || file.read_exact(&mut h).is_err() || &h[..4] != b"wvpk" { break; } // end, or the APEv2 tag
                let hd = wavicle::BlockHeader::parse(&h).map_err(|e| format!("WavPack: {e}"))?;
                if hd.block_samples > 0 {
                    if !(hd.flags.initial_block() && hd.flags.final_block()) { return Err("WavPack com mais de 2 canais não é suportado".into()); }
                    blocks.push(Blk { off: pos, len: hd.block_len(), index: hd.block_index, samples: hd.block_samples });
                }
                pos += hd.block_len() as u64;
            }
            let first = blocks.first().ok_or("WavPack vazio")?;
            let mut raw = Vec::new();
            let d = decode(&mut file, first, &mut raw)?;
            // indexes come from the file: a block numbered before the first must not wrap around
            let frames = blocks.last().map(|b| (b.index + b.samples as u64).saturating_sub(first.index)).unwrap_or(0);
            let bits = out_bits(d.bits_per_sample, d.is_float);
            Ok(Wv {
                file, blocks, next: 0, float: d.is_float, shift: 32 - d.bits_per_sample.clamp(8, 32), raw,
                spec: Spec { rate: d.sample_rate, channels: u16::try_from(d.channels).unwrap_or(0), bits, frames }.checked()?,
            })
        }
    }

    impl Pcm for Wv {
        fn spec(&self) -> &Spec { &self.spec }
        fn seek(&mut self, frame: u64) -> Result<u64, String> {
            let base = self.blocks[0].index;
            let i = self.blocks.partition_point(|b| (b.index + b.samples as u64).saturating_sub(base) <= frame).min(self.blocks.len() - 1);
            self.next = i;
            Ok(self.blocks[i].index.saturating_sub(base).min(frame))
        }
        fn read(&mut self, out: &mut Vec<i32>) -> Result<bool, String> {
            let Some(b) = self.blocks.get(self.next) else { return Ok(false) };
            let d = decode(&mut self.file, b, &mut self.raw)?;
            self.next += 1;
            if self.float {
                out.extend(d.samples.iter().map(|&s| (f32::from_bits(s as u32).clamp(-1.0, 1.0) as f64 * 2147483647.0) as i32));
            } else {
                out.extend(d.samples.iter().map(|&s| s << self.shift));
            }
            Ok(true)
        }
    }
}

// ---------------------------------------------------------------- Monkey's Audio (ape-decoder)
mod ape {
    use super::*;

    pub struct Ape { dec: ape_decoder::ApeDecoder<BufReader<File>>, next: u32, src_bits: u16, spec: Spec }

    impl Ape {
        pub fn open(path: &Path) -> Result<Self, String> {
            let dec = ape_decoder::ApeDecoder::new(BufReader::new(File::open(path).map_err(|e| e.to_string())?)).map_err(|e| format!("APE: {e}"))?;
            let i = dec.info();
            let spec = Spec { rate: i.sample_rate, channels: i.channels, bits: out_bits(i.bits_per_sample as u32, false), frames: i.total_samples }.checked()?;
            Ok(Ape { src_bits: i.bits_per_sample, dec, next: 0, spec })
        }
    }

    impl Pcm for Ape {
        fn spec(&self) -> &Spec { &self.spec }
        fn seek(&mut self, frame: u64) -> Result<u64, String> {
            if self.dec.total_frames() == 0 { return Ok(0); }
            let r = self.dec.seek(frame).map_err(|e| format!("APE: {e}"))?;
            self.next = r.frame_index;
            Ok(r.actual_sample.saturating_sub(r.skip_samples as u64).min(frame))
        }
        fn read(&mut self, out: &mut Vec<i32>) -> Result<bool, String> {
            if self.next >= self.dec.total_frames() { return Ok(false); }
            let pcm = self.dec.decode_frame(self.next).map_err(|e| format!("APE: {e}"))?;
            self.next += 1;
            match self.src_bits {
                8 => out.extend(pcm.iter().map(|&b| (b as i32 - 128) << 24)),
                16 => out.extend(pcm.as_chunks::<2>().0.iter().map(|c| (i16::from_le_bytes(*c) as i32) << 16)),
                24 => out.extend(pcm.as_chunks::<3>().0.iter().map(|c| i32::from_le_bytes([0, c[0], c[1], c[2]]))),
                _ => out.extend(pcm.as_chunks::<4>().0.iter().map(|c| i32::from_le_bytes(*c))),
            }
            Ok(true)
        }
    }
}

// ---------------------------------------------------------------- DSD (DSF / DSDIFF) → PCM
pub(crate) mod dsd {
    //! 1-bit DSD at 2.8224 MHz (DSD64) and up, low-pass filtered and decimated by 32 to 88.2 kHz (DSD64) /
    //! 176.4 kHz (DSD128); DSD256+ is decimated further so the output stays ≤ 192 kHz. The filter is a
    //! linear-phase windowed-sinc FIR (Blackman, cutoff at the output Nyquist, ≥ 74 dB stop band from
    //! 0.75·fs_out, flat to 22 kHz at DSD64), evaluated with 256-entry tables per input byte, so each output
    //! sample costs 1.5·D table look-ups. Output is 24-bit PCM at the DSD level (0 dB SACD ≈ -6 dBFS).
    use super::*;

    pub(crate) const IDLE: u8 = 0x69; // DSD silence pattern: keeps the filter quiet at the start and after seeks

    pub(crate) struct Filter { pub step: usize, pub taps: usize, table: Vec<[f32; 256]> }

    impl Filter {
        /// `decim`: DSD samples per output sample (32, 64, …).
        pub(crate) fn new(decim: usize) -> Self {
            let n = 12 * decim; // taps
            let fc = 0.5 / decim as f64; // cycles per DSD sample: the output's Nyquist
            let mid = (n - 1) as f64 / 2.0;
            let mut h: Vec<f64> = (0..n).map(|i| {
                let x = i as f64 - mid;
                let sinc = if x == 0.0 { 2.0 * fc } else { (2.0 * std::f64::consts::PI * fc * x).sin() / (std::f64::consts::PI * x) };
                let w = 0.42 - 0.5 * (2.0 * std::f64::consts::PI * i as f64 / (n - 1) as f64).cos() + 0.08 * (4.0 * std::f64::consts::PI * i as f64 / (n - 1) as f64).cos();
                sinc * w
            }).collect();
            let sum: f64 = h.iter().sum();
            h.iter_mut().for_each(|v| *v /= sum);
            // table[k][byte]: contribution of the k-th most recent byte (MSB = oldest bit)
            let table = (0..n / 8).map(|k| {
                let mut t = [0f32; 256];
                for (b, v) in t.iter_mut().enumerate() {
                    *v = (0..8).map(|j| if (b >> j) & 1 == 1 { h[8 * k + j] } else { -h[8 * k + j] }).sum::<f64>() as f32;
                }
                t
            }).collect();
            Filter { step: decim / 8, taps: n / 8, table }
        }
        /// One output sample whose most recent input byte is `hist[at]` (MSB-first bytes).
        #[inline]
        pub(crate) fn at(&self, hist: &[u8], at: usize) -> f32 {
            let mut y = 0f32;
            for (k, t) in self.table.iter().enumerate() { y += t[hist[at - k] as usize]; }
            y
        }
    }

    #[derive(Clone, Copy)]
    enum Layout { Dsf { block: u64 }, Dff }

    pub struct Dsd { file: BufReader<File>, layout: Layout, data: u64, ch: usize, bytes: u64, lsb: bool, next: u64, f: Filter, hist: Vec<Vec<u8>>, spec: Spec }

    fn rev(b: u8) -> u8 { b.reverse_bits() }

    /// The PROP/SND chunk's sub-chunks (FS, CHNL, CMPR). Sizes are untrusted: every bound saturates at the buffer.
    pub(crate) fn prop(p: &[u8], rate: &mut u32, ch: &mut usize) -> Result<(), String> {
        let mut o = 4; // "SND "
        while p.len().saturating_sub(o) >= 12 {
            let id = &p[o..o + 4];
            let sz = u64::from_be_bytes(p[o + 4..o + 12].try_into().unwrap());
            let start = o + 12;
            let end = usize::try_from(sz).map_or(p.len(), |n| start.saturating_add(n).min(p.len()));
            let d = &p[start..end];
            match id {
                b"FS  " if d.len() >= 4 => *rate = u32::from_be_bytes(d[..4].try_into().unwrap()),
                b"CHNL" if d.len() >= 2 => *ch = u16::from_be_bytes([d[0], d[1]]) as usize,
                b"CMPR" if d.len() >= 4 && &d[..4] != b"DSD " => return Err("DFF comprimido (DST) não é suportado".into()),
                _ => {}
            }
            let Some(next) = usize::try_from(sz.saturating_add(sz & 1)).ok().and_then(|n| start.checked_add(n)) else { break };
            o = next;
        }
        Ok(())
    }

    impl Dsd {
        pub fn open(path: &Path) -> Result<Self, String> {
            let mut file = BufReader::new(File::open(path).map_err(|e| e.to_string())?);
            let e = |e: io::Error| e.to_string();
            let mut h = [0u8; 4];
            file.read_exact(&mut h).map_err(e)?;
            let (layout, data, ch, rate, bytes, lsb) = if &h == b"DSD " {
                // DSF: "DSD " chunk (28 bytes), "fmt " chunk (52), "data" chunk header (12), then 4096-byte blocks per channel
                let mut b = [0u8; 92 - 4];
                file.read_exact(&mut b).map_err(e)?;
                let le32 = |o: usize| u32::from_le_bytes(b[o - 4..o].try_into().unwrap());
                let le64 = |o: usize| u64::from_le_bytes(b[o - 4..o + 4].try_into().unwrap());
                if &b[24..28] != b"fmt " || &b[76..80] != b"data" { return Err("DSF inválido".into()); }
                if le32(44) != 0 { return Err("DSF comprimido não é suportado".into()); }
                let (ch, rate, bps, count, block) = (le32(52) as usize, le32(56), le32(60), le64(64), le32(72) as u64);
                if ch == 0 || ch > 6 || block == 0 { return Err("DSF inválido".into()); }
                let data_len = le64(84).saturating_sub(12);
                let groups = data_len / (block * ch as u64);
                (Layout::Dsf { block }, 92u64, ch, rate, (count / 8).min(groups * block), bps == 1)
            } else if &h == b"FRM8" {
                // DSDIFF (big-endian chunks): PROP/SND holds FS, CHNL, CMPR; "DSD " holds byte-interleaved channels
                let mut b = [0u8; 12];
                file.read_exact(&mut b).map_err(e)?;
                if &b[8..12] != b"DSD " { return Err("DFF inválido".into()); }
                let file_len = file.get_ref().metadata().map_err(e)?.len();
                let (mut rate, mut ch, mut data, mut len) = (0u32, 0usize, 0u64, 0u64);
                let mut pos = 16u64;
                let mut hd = [0u8; 12];
                while file.seek(SeekFrom::Start(pos)).is_ok() && file.read_exact(&mut hd).is_ok() {
                    let size = u64::from_be_bytes(hd[4..12].try_into().unwrap());
                    let body = pos + 12;
                    match &hd[..4] {
                        b"PROP" => {
                            let mut p = vec![0u8; size.min(1 << 16) as usize];
                            file.read_exact(&mut p).map_err(e)?;
                            prop(&p, &mut rate, &mut ch)?;
                        }
                        // a chunk may claim more than the file holds: only what is really there is audio
                        b"DSD " => { data = body; len = size.min(file_len.saturating_sub(body)); }
                        b"DST " => return Err("DFF comprimido (DST) não é suportado".into()),
                        _ => {}
                    }
                    // sizes come from the file: an overflowing one ends the walk instead of wrapping back to the start
                    let Some(next) = body.checked_add(size).and_then(|n| n.checked_add(size & 1)) else { break };
                    pos = next;
                }
                if ch == 0 || ch > 6 || data == 0 { return Err("DFF inválido".into()); }
                (Layout::Dff, data, ch, rate, len / ch as u64, false)
            } else {
                return Err("não é DSD".into());
            };
            if rate < 2_822_400 { return Err("taxa DSD inválida".into()); }
            let mut decim = 32usize;
            while rate as usize / decim > 192_000 { decim *= 2; }
            let f = Filter::new(decim);
            let spec = Spec { rate: rate / decim as u32, channels: ch as u16, bits: 24, frames: bytes / f.step as u64 }.checked()?;
            Ok(Dsd { file, layout, data, ch, bytes, lsb, next: 0, hist: vec![vec![IDLE; f.taps]; ch], f, spec })
        }

        /// Read up to 4096 bytes per channel at `self.next` into `cur` (MSB-first), returns the count.
        fn fill(&mut self, cur: &mut [Vec<u8>]) -> io::Result<usize> {
            let left = self.bytes.saturating_sub(self.next);
            let n = match self.layout {
                Layout::Dsf { block } => {
                    let (blk, inb) = (self.next / block, self.next % block);
                    let n = (block - inb).min(left).min(1 << 16) as usize;
                    for (c, v) in cur.iter_mut().enumerate() {
                        v.resize(n, 0);
                        self.file.seek(SeekFrom::Start(self.data + (blk * self.ch as u64 + c as u64) * block + inb))?;
                        self.file.read_exact(v)?;
                    }
                    n
                }
                Layout::Dff => {
                    let n = left.min(4096) as usize;
                    let mut raw = vec![0u8; n * self.ch];
                    self.file.seek(SeekFrom::Start(self.data + self.next * self.ch as u64))?;
                    self.file.read_exact(&mut raw)?;
                    for (c, v) in cur.iter_mut().enumerate() { v.clear(); v.extend(raw.iter().skip(c).step_by(self.ch)); }
                    n
                }
            };
            if self.lsb { for v in cur.iter_mut() { v.iter_mut().for_each(|b| *b = rev(*b)); } }
            self.next += n as u64;
            Ok(n)
        }
    }

    impl Pcm for Dsd {
        fn spec(&self) -> &Spec { &self.spec }
        fn seek(&mut self, frame: u64) -> Result<u64, String> {
            // start early enough that the filter's history is real data, then the caller discards the lead-in
            let step = self.f.step as u64;
            let lead = (self.f.taps as u64).div_ceil(step) + 1;
            let start = frame.saturating_sub(lead).min(self.spec.frames);
            self.next = start * step;
            for h in self.hist.iter_mut() { h.iter_mut().for_each(|b| *b = IDLE); }
            Ok(start)
        }
        fn read(&mut self, out: &mut Vec<i32>) -> Result<bool, String> {
            let step = self.f.step;
            if self.next / step as u64 >= self.spec.frames { return Ok(false); }
            let mut cur = vec![Vec::new(); self.ch];
            let n = self.fill(&mut cur).map_err(|e| e.to_string())?;
            let n = n - n % step; // a partial last group is dropped
            if n == 0 { return Ok(false); }
            let taps = self.f.taps;
            let frames = n / step;
            let base = out.len();
            out.resize(base + frames * self.ch, 0);
            for (c, bytes) in cur.iter().enumerate() {
                let h = &mut self.hist[c];
                h.truncate(taps);
                h.extend_from_slice(&bytes[..n]);
                for i in 0..frames {
                    let y = self.f.at(h, taps + i * step + step - 1);
                    out[base + i * self.ch + c] = (y.clamp(-1.0, 1.0) as f64 * 2147483647.0) as i32;
                }
                let keep = h.len() - taps;
                h.drain(..keep);
            }
            Ok(true)
        }
    }
}

#[cfg(test)]
#[path = "decode_tests.rs"]
mod tests;
