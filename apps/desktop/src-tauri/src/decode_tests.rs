//! Decode tests on synthetic files only: every fixture is generated here (sine waves written as AIFF, ALAC-in-MP4,
//! WavPack, Monkey's Audio, DSF and DFF), decoded back, and checked for exact samples, length, pitch and seeking.
//! `cargo test --release decode -- --nocapture` also prints time-to-first-byte numbers for the HTTP proxy.

use super::*;
use std::io::{BufRead, BufReader as BR};
use std::path::PathBuf;
use std::time::{Duration, Instant};

fn tmp(name: &str) -> PathBuf {
    std::env::temp_dir().join(format!("rizetune-dec-{}-{name}", std::process::id()))
}
struct Tmp(PathBuf);
impl Drop for Tmp { fn drop(&mut self) { let _ = std::fs::remove_file(&self.0); } }
fn save(name: &str, bytes: &[u8]) -> Tmp { let p = tmp(name); std::fs::write(&p, bytes).unwrap(); Tmp(p) }

/// Interleaved integer sine: channel c plays `freq · (1 + c/2)` at `amp` of full scale for `bits`.
fn sine(rate: u32, ch: usize, frames: usize, freq: f64, amp: f64, bits: u32) -> Vec<i32> {
    let full = ((1i64 << (bits - 1)) - 1) as f64;
    let mut v = Vec::with_capacity(frames * ch);
    for i in 0..frames {
        for c in 0..ch {
            let f = freq * (1.0 + c as f64 / 2.0);
            v.push((amp * full * (2.0 * std::f64::consts::PI * f * i as f64 / rate as f64).sin()).round() as i32);
        }
    }
    v
}

/// Decode a whole file through the same path the proxy uses.
fn decode_all(p: &Path) -> (Spec, Vec<i32>) {
    let mut s = open(p).unwrap_or_else(|e| panic!("open {}: {e}", p.display()));
    let spec = s.spec().clone();
    assert_eq!(s.seek(0).unwrap(), 0);
    let mut out = Vec::new();
    while s.read(&mut out).unwrap() {}
    (spec, out)
}

/// Frequency of channel `c` from its zero crossings.
fn pitch(x: &[i32], ch: usize, c: usize, rate: u32) -> f64 {
    let s: Vec<i32> = x.iter().skip(c).step_by(ch).copied().collect();
    let mut cross = Vec::new();
    for i in 1..s.len() { if s[i - 1] < 0 && s[i] >= 0 { cross.push(i); } }
    let (a, b) = (cross[1], *cross.last().unwrap());
    (cross.len() - 2) as f64 * rate as f64 / (b - a) as f64
}

/// The whole WAV stream, then byte windows (aligned or not) fetched with a fresh decoder must match it exactly.
fn check_seeking(p: &Path) -> Vec<u8> {
    let mut s = open(p).unwrap();
    let (h, data) = layout(s.spec());
    let size = h.len() as u64 + data;
    let mut full = Vec::new();
    write_range(s.as_mut(), 0, size - 1, &mut full).unwrap();
    assert_eq!(full.len() as u64, size);
    assert_eq!(&full[..4], b"RIFF");
    for a in [1u64, 40, h.len() as u64, size / 3 + 1, size / 2, size - 7_001, size - 5] {
        let b = (a + 6_000).min(size - 1);
        let mut part = Vec::new();
        let mut s = open(p).unwrap();
        write_range(s.as_mut(), a, b, &mut part).unwrap();
        assert!(part == full[a as usize..=b as usize], "range {a}-{b} differs for {}", p.display());
    }
    full
}

fn to_bits(full_scale: &[i32], bits: u32) -> Vec<i32> { full_scale.iter().map(|s| s >> (32 - bits)).collect() }

/// A classic PCM WAV (the APE encoder's input).
fn wav_bytes(rate: u32, ch: u16, bits: u16, pcm: &[i32]) -> Vec<u8> {
    let len = (pcm.len() * bits as usize / 8) as u32;
    let align = ch * bits / 8;
    let mut v = b"RIFF".to_vec();
    v.extend((36 + len).to_le_bytes());
    v.extend_from_slice(b"WAVEfmt ");
    v.extend(16u32.to_le_bytes());
    v.extend(1u16.to_le_bytes());
    v.extend(ch.to_le_bytes());
    v.extend(rate.to_le_bytes());
    v.extend((rate * align as u32).to_le_bytes());
    v.extend(align.to_le_bytes());
    v.extend(bits.to_le_bytes());
    v.extend_from_slice(b"data");
    v.extend(len.to_le_bytes());
    for s in pcm { v.extend_from_slice(&s.to_le_bytes()[..bits as usize / 8]); }
    v
}

// ---------------------------------------------------------------- AIFF
fn ext80(rate: u32) -> [u8; 10] {
    let e = 31 - rate.leading_zeros();
    let mut b = [0u8; 10];
    b[..2].copy_from_slice(&((16383 + e) as u16).to_be_bytes());
    b[2..].copy_from_slice(&((rate as u64) << (63 - e)).to_be_bytes());
    b
}
fn aiff(rate: u32, ch: u16, bits: u16, pcm: &[i32]) -> Vec<u8> {
    let frames = pcm.len() as u32 / ch as u32;
    let mut data = Vec::new();
    for s in pcm { data.extend_from_slice(&s.to_be_bytes()[4 - bits as usize / 8..]); }
    let mut f = b"FORM".to_vec();
    f.extend((4 + 8 + 18 + 8 + 8 + data.len() as u32).to_be_bytes());
    f.extend_from_slice(b"AIFFCOMM");
    f.extend(18u32.to_be_bytes());
    f.extend(ch.to_be_bytes());
    f.extend(frames.to_be_bytes());
    f.extend(bits.to_be_bytes());
    f.extend(ext80(rate));
    f.extend_from_slice(b"SSND");
    f.extend((8 + data.len() as u32).to_be_bytes());
    f.extend([0; 8]);
    f.extend(data);
    f
}

#[test]
fn aiff_24bit_96k() {
    let pcm = sine(96_000, 2, 96_000 * 3, 1000.0, 0.5, 24);
    let f = save("a.aiff", &aiff(96_000, 2, 24, &pcm));
    assert_eq!(kind(&f.0), Some(Kind::Symphonia));
    let (spec, out) = decode_all(&f.0);
    assert_eq!((spec.rate, spec.channels, spec.bits, spec.frames), (96_000, 2, 24, 96_000 * 3));
    assert!(to_bits(&out, 24) == pcm, "AIFF samples must come back bit-exact");
    assert!((pitch(&out, 2, 0, 96_000) - 1000.0).abs() < 1.0);
    assert!((pitch(&out, 2, 1, 96_000) - 1500.0).abs() < 1.0);
    check_seeking(&f.0);
}

// ---------------------------------------------------------------- ALAC in MP4 (uncompressed "escape" frames: a valid ALAC stream)
struct Bits { out: Vec<u8>, acc: u32, n: u32 }
impl Bits {
    fn new() -> Self { Bits { out: Vec::new(), acc: 0, n: 0 } }
    fn put(&mut self, v: u32, bits: u32) {
        for i in (0..bits).rev() {
            self.acc = (self.acc << 1) | ((v >> i) & 1);
            self.n += 1;
            if self.n == 8 { self.out.push(self.acc as u8); self.acc = 0; self.n = 0; }
        }
    }
    fn done(mut self) -> Vec<u8> { if self.n > 0 { self.put(0, 8 - self.n); } self.out }
}
fn bx(t: &[u8; 4], body: &[u8]) -> Vec<u8> {
    let mut v = (8 + body.len() as u32).to_be_bytes().to_vec();
    v.extend_from_slice(t);
    v.extend_from_slice(body);
    v
}
fn fbx(t: &[u8; 4], vf: u32, body: &[u8]) -> Vec<u8> { let mut b = vf.to_be_bytes().to_vec(); b.extend_from_slice(body); bx(t, &b) }
fn cat(parts: &[Vec<u8>]) -> Vec<u8> { parts.concat() }
fn u32b(v: u32) -> Vec<u8> { v.to_be_bytes().to_vec() }
fn u16b(v: u16) -> Vec<u8> { v.to_be_bytes().to_vec() }

fn alac_m4a(rate: u32, ch: u16, bits: u16, pcm: &[i32]) -> Vec<u8> {
    const FL: usize = 4096;
    let frames = pcm.len() / ch as usize;
    let mask = ((1u64 << bits) - 1) as u32;
    let mut packets = Vec::new();
    for start in (0..frames).step_by(FL) {
        let n = FL.min(frames - start);
        let mut b = Bits::new();
        b.put(if ch == 2 { 1 } else { 0 }, 3); // CPE / SCE
        b.put(0, 4);
        b.put(0, 12);
        b.put((n < FL) as u32, 1); // partial frame → explicit sample count
        b.put(0, 2);
        b.put(1, 1); // not compressed
        if n < FL { b.put(n as u32, 32); }
        for s in &pcm[start * ch as usize..(start + n) * ch as usize] { b.put(*s as u32 & mask, bits as u32); }
        b.put(7, 3); // END
        packets.push((n, b.done()));
    }
    let mut cookie = u32b(FL as u32);
    cookie.extend_from_slice(&[0, bits as u8, 40, 10, 14, ch as u8]);
    cookie.extend(u16b(255));
    cookie.extend(u32b(0));
    cookie.extend(u32b(0));
    cookie.extend(u32b(rate));
    let entry = cat(&[vec![0; 6], u16b(1), u16b(0), u16b(0), u32b(0), u16b(ch), u16b(bits), u16b(0), u16b(0),
        u32b(if rate < 65536 { rate << 16 } else { 0 }), fbx(b"alac", 0, &cookie)]);
    let stsd = fbx(b"stsd", 0, &cat(&[u32b(1), bx(b"alac", &entry)]));
    let full = packets.iter().filter(|p| p.0 == FL).count() as u32;
    let mut runs = vec![];
    if full > 0 { runs.push((full, FL as u32)); }
    if let Some(l) = packets.last().filter(|p| p.0 < FL) { runs.push((1, l.0 as u32)); }
    let stts = fbx(b"stts", 0, &cat(&[u32b(runs.len() as u32), runs.iter().flat_map(|(c, d)| cat(&[u32b(*c), u32b(*d)])).collect()]));
    let stsc = fbx(b"stsc", 0, &cat(&[u32b(1), u32b(1), u32b(packets.len() as u32), u32b(1)]));
    let stsz = fbx(b"stsz", 0, &cat(&[u32b(0), u32b(packets.len() as u32), packets.iter().flat_map(|p| u32b(p.1.len() as u32)).collect()]));
    let ftyp = bx(b"ftyp", &cat(&[b"M4A ".to_vec(), u32b(0), b"M4A mp42isom".to_vec()]));
    let matrix: Vec<u8> = [0x10000u32, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000].iter().flat_map(|v| u32b(*v)).collect();
    let moov = |chunk_off: u32| {
        let stco = fbx(b"stco", 0, &cat(&[u32b(1), u32b(chunk_off)]));
        let stbl = bx(b"stbl", &cat(&[stsd.clone(), stts.clone(), stsc.clone(), stsz.clone(), stco]));
        let dinf = bx(b"dinf", &fbx(b"dref", 0, &cat(&[u32b(1), fbx(b"url ", 1, &[])])));
        let minf = bx(b"minf", &cat(&[fbx(b"smhd", 0, &[0; 4]), dinf, stbl]));
        let hdlr = fbx(b"hdlr", 0, &cat(&[u32b(0), b"soun".to_vec(), vec![0; 12], b"SoundHandler\0".to_vec()]));
        let mdhd = fbx(b"mdhd", 0, &cat(&[u32b(0), u32b(0), u32b(rate), u32b(frames as u32), u16b(0x55c4), u16b(0)]));
        let mdia = bx(b"mdia", &cat(&[mdhd, hdlr, minf]));
        let tkhd = fbx(b"tkhd", 7, &cat(&[u32b(0), u32b(0), u32b(1), u32b(0), u32b(frames as u32), vec![0; 8], u16b(0), u16b(0), u16b(0x100), u16b(0), matrix.clone(), u32b(0), u32b(0)]));
        let trak = bx(b"trak", &cat(&[tkhd, mdia]));
        let mvhd = fbx(b"mvhd", 0, &cat(&[u32b(0), u32b(0), u32b(rate), u32b(frames as u32), u32b(0x10000), u16b(0x100), vec![0; 10], matrix.clone(), vec![0; 24], u32b(2)]));
        bx(b"moov", &cat(&[mvhd, trak]))
    };
    let off = (ftyp.len() + moov(0).len() + 8) as u32;
    let mdat = bx(b"mdat", &packets.iter().flat_map(|p| p.1.clone()).collect::<Vec<u8>>());
    cat(&[ftyp, moov(off), mdat])
}

#[test]
fn alac_24bit_192k() {
    let pcm = sine(192_000, 2, 192_000 * 2 + 777, 440.0, 0.7, 24);
    let f = save("a.m4a", &alac_m4a(192_000, 2, 24, &pcm));
    assert_eq!(kind(&f.0), Some(Kind::Symphonia));
    let (spec, out) = decode_all(&f.0);
    assert_eq!((spec.rate, spec.channels, spec.bits, spec.frames), (192_000, 2, 24, 192_000 * 2 + 777));
    assert!(to_bits(&out, 24) == pcm, "ALAC must decode bit-exact");
    assert!((pitch(&out, 2, 0, 192_000) - 440.0).abs() < 0.5);
    check_seeking(&f.0);
}

#[test]
fn alac_16bit_mono() {
    let pcm = sine(44_100, 1, 44_100, 2000.0, 0.3, 16);
    let f = save("m.m4a", &alac_m4a(44_100, 1, 16, &pcm));
    let (spec, out) = decode_all(&f.0);
    assert_eq!((spec.rate, spec.channels, spec.bits), (44_100, 1, 16));
    assert!(to_bits(&out, 16) == pcm);
    check_seeking(&f.0);
}

// ---------------------------------------------------------------- WavPack (encoded with wavicle's encoder)
#[test]
fn wavpack_24bit_96k() {
    let pcm = sine(96_000, 2, 96_000 * 4 + 123, 1000.0, 0.6, 24);
    let wv = wavicle::encode_int(wavicle::EncodeParams { channels: 2, sample_rate: 96_000, bits_per_sample: 24 }, &pcm).unwrap();
    assert!(wv.len() < pcm.len() * 3, "the fixture really is compressed");
    let f = save("a.wv", &wv);
    assert_eq!(kind(&f.0), Some(Kind::WavPack));
    let (spec, out) = decode_all(&f.0);
    assert_eq!((spec.rate, spec.channels, spec.bits, spec.frames), (96_000, 2, 24, 96_000 * 4 + 123));
    assert!(to_bits(&out, 24) == pcm, "WavPack must decode bit-exact");
    check_seeking(&f.0);
}

#[test]
fn wavpack_16bit_with_id3_in_front() {
    let pcm = sine(44_100, 2, 44_100 * 2, 523.25, 0.4, 16);
    let mut wv = vec![b'I', b'D', b'3', 3, 0, 0, 0, 0, 0, 20];
    wv.extend_from_slice(&[0; 20]);
    wv.extend(wavicle::encode_int(wavicle::EncodeParams { channels: 2, sample_rate: 44_100, bits_per_sample: 16 }, &pcm).unwrap());
    let f = save("b.wv", &wv);
    assert_eq!(kind(&f.0), Some(Kind::WavPack));
    let (_, out) = decode_all(&f.0);
    assert!(to_bits(&out, 16) == pcm);
}

// ---------------------------------------------------------------- Monkey's Audio (encoded with oxideav-ape, decoded with ape-decoder)
#[test]
fn ape_16bit_and_24bit() {
    for (bits, rate, secs) in [(16u16, 44_100u32, 8usize), (24, 96_000, 4)] {
        let pcm = sine(rate, 2, rate as usize * secs + 999, 880.0, 0.5, bits as u32);
        let ape = oxideav_ape::encode_wav(&wav_bytes(rate, 2, bits, &pcm), oxideav_ape::CompressionLevel::Normal).unwrap();
        let f = save(&format!("a{bits}.ape"), &ape);
        assert_eq!(kind(&f.0), Some(Kind::Ape));
        let (spec, out) = decode_all(&f.0);
        assert_eq!((spec.rate, spec.channels, spec.bits, spec.frames), (rate, 2, bits, pcm.len() as u64 / 2));
        assert!(to_bits(&out, bits as u32) == pcm, "APE {bits}-bit must decode bit-exact");
        check_seeking(&f.0);
    }
}

// ---------------------------------------------------------------- DSD
/// Second-order sigma-delta modulator: a test DSD signal (channel c: `freq · (1 + 2c)`).
fn dsd_bits(rate: u32, ch: usize, secs: f64, freq: f64, amp: f64) -> Vec<Vec<bool>> {
    let n = (rate as f64 * secs) as usize / 8 * 8;
    (0..ch).map(|c| {
        let (mut i1, mut i2, mut y) = (0f64, 0f64, 1f64);
        (0..n).map(|i| {
            let x = amp * (2.0 * std::f64::consts::PI * freq * (1.0 + 2.0 * c as f64) * i as f64 / rate as f64).sin();
            i1 += x - y;
            i2 += i1 - y;
            y = if i2 >= 0.0 { 1.0 } else { -1.0 };
            y > 0.0
        }).collect()
    }).collect()
}
fn pack_bits(b: &[bool], lsb_first: bool) -> Vec<u8> {
    b.chunks(8).map(|c| c.iter().enumerate().fold(0u8, |acc, (j, &v)| acc | ((v as u8) << if lsb_first { j } else { 7 - j }))).collect()
}
fn dsf(rate: u32, bits: &[Vec<bool>]) -> Vec<u8> {
    const BLK: usize = 4096;
    let ch = bits.len();
    let per: Vec<Vec<u8>> = bits.iter().map(|b| pack_bits(b, true)).collect();
    let groups = per[0].len().div_ceil(BLK);
    let mut data = Vec::new();
    for g in 0..groups { for p in &per { let mut blk = p[g * BLK..((g + 1) * BLK).min(p.len())].to_vec(); blk.resize(BLK, 0); data.extend(blk); } }
    let total = 28 + 52 + 12 + data.len() as u64;
    let mut f = b"DSD ".to_vec();
    f.extend(28u64.to_le_bytes()); f.extend(total.to_le_bytes()); f.extend(0u64.to_le_bytes());
    f.extend_from_slice(b"fmt "); f.extend(52u64.to_le_bytes()); f.extend(1u32.to_le_bytes()); f.extend(0u32.to_le_bytes());
    f.extend((if ch == 2 { 2u32 } else { 1 }).to_le_bytes()); f.extend((ch as u32).to_le_bytes()); f.extend(rate.to_le_bytes()); f.extend(1u32.to_le_bytes());
    f.extend((bits[0].len() as u64).to_le_bytes()); f.extend((BLK as u32).to_le_bytes()); f.extend(0u32.to_le_bytes());
    f.extend_from_slice(b"data"); f.extend((12 + data.len() as u64).to_le_bytes());
    f.extend(data);
    f
}
fn dff(rate: u32, bits: &[Vec<bool>]) -> Vec<u8> {
    let ch = bits.len();
    let per: Vec<Vec<u8>> = bits.iter().map(|b| pack_bits(b, false)).collect();
    let mut data = Vec::new();
    for i in 0..per[0].len() { for p in &per { data.push(p[i]); } }
    let ck = |id: &[u8; 4], body: &[u8]| { let mut v = id.to_vec(); v.extend((body.len() as u64).to_be_bytes()); v.extend_from_slice(body); if body.len() % 2 == 1 { v.push(0); } v };
    let mut chnl = (ch as u16).to_be_bytes().to_vec();
    for c in 0..ch { chnl.extend_from_slice(if c == 0 { b"SLFT" } else { b"SRGT" }); }
    let prop = cat(&[b"SND ".to_vec(), ck(b"FS  ", &rate.to_be_bytes()), ck(b"CHNL", &chnl), ck(b"CMPR", b"DSD \x0enot compressed\0")]);
    let body = cat(&[b"DSD ".to_vec(), ck(b"FVER", &0x01050000u32.to_be_bytes()), ck(b"PROP", &prop), ck(b"DSD ", &data)]);
    let mut f = b"FRM8".to_vec();
    f.extend((body.len() as u64).to_be_bytes());
    f.extend(body);
    f
}

fn rms(x: &[i32], ch: usize, c: usize, skip: usize) -> f64 {
    let s: Vec<f64> = x.iter().skip(c + skip * ch).step_by(ch).map(|&v| v as f64 / 2147483648.0).collect();
    (s.iter().map(|v| v * v).sum::<f64>() / s.len() as f64).sqrt()
}

#[test]
fn dsd64_dsf_and_dff() {
    let bits = dsd_bits(2_822_400, 2, 1.5, 1000.0, 0.5);
    let a = save("a.dsf", &dsf(2_822_400, &bits));
    let b = save("a.dff", &dff(2_822_400, &bits));
    assert_eq!(kind(&a.0), Some(Kind::Dsf));
    assert_eq!(kind(&b.0), Some(Kind::Dff));
    let (spec, out) = decode_all(&a.0);
    assert_eq!((spec.rate, spec.channels, spec.bits), (88_200, 2, 24));
    assert_eq!(spec.frames, bits[0].len() as u64 / 32);
    assert_eq!(out.len() as u64, spec.frames * 2);
    // pitch and level survive the 1-bit → PCM conversion (0.5 amplitude sine → RMS 0.354)
    assert!((pitch(&out, 2, 0, 88_200) - 1000.0).abs() < 1.0, "{}", pitch(&out, 2, 0, 88_200));
    assert!((pitch(&out, 2, 1, 88_200) - 3000.0).abs() < 3.0);
    let (r0, r1) = (rms(&out, 2, 0, 2000), rms(&out, 2, 1, 2000));
    assert!((r0 - 0.3536).abs() < 0.02 && (r1 - 0.3536).abs() < 0.02, "rms {r0} {r1}");
    // DSF (LSB-first, 4 KB blocks per channel) and DFF (MSB-first, byte-interleaved) carry the same bits
    let (_, out2) = decode_all(&b.0);
    assert!(out == out2, "DSF and DFF must decode to identical PCM");
    check_seeking(&a.0);
    check_seeking(&b.0);
}

#[test]
fn dsd128_decimates_to_176k() {
    let bits = dsd_bits(5_644_800, 1, 0.5, 5000.0, 0.4);
    let a = save("b.dsf", &dsf(5_644_800, &bits));
    let (spec, out) = decode_all(&a.0);
    assert_eq!((spec.rate, spec.channels), (176_400, 1));
    assert!((pitch(&out, 1, 0, 176_400) - 5000.0).abs() < 5.0);
    // the modulator's high-frequency noise is filtered out: what is left is the sine (RMS 0.283) plus very little
    let r = rms(&out, 1, 0, 2000);
    assert!((r - 0.2828).abs() < 0.015, "rms {r}");
}

#[test]
fn plain_formats_are_left_alone() {
    let pcm = sine(44_100, 2, 4410, 1000.0, 0.5, 16);
    let f = save("p.wav", &wav_bytes(44_100, 2, 16, &pcm));
    assert_eq!(kind(&f.0), None);
    let g = save("p.flac", b"fLaC\0\0\0\x22aaaaaaaaaaaaaaaaaaaaaaaaaa");
    assert_eq!(kind(&g.0), None);
    let h = save("p.mp3", &[0xff, 0xfb, 0x90, 0x64, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
    assert_eq!(kind(&h.0), None);
    // garbage that looks like a hi-res file fails cleanly (415 from the proxy), never panics
    let j = save("bad.dsf", b"DSD \x1c\0\0\0\0\0\0\0garbage garbage garbage");
    assert!(open(&j.0).is_err());
    let k = save("bad.ape", b"MAC \x96\x0f\0\0garbage garbage garbage garbage garbage");
    assert!(open(&k.0).is_err());
    let l = save("bad.wv", b"wvpk\x10\0\0\0garbage garbage garbage garbage garbage");
    assert!(open(&l.0).is_err());
}

/// DSDIFF chunk sizes are 64-bit numbers straight from the file: none may wrap, slice out of bounds or loop forever.
#[test]
fn dff_hostile_sizes_fail_cleanly() {
    let ck = |id: &[u8; 4], size: u64, body: &[u8]| { let mut v = id.to_vec(); v.extend(size.to_be_bytes()); v.extend_from_slice(body); v };
    let fs = ck(b"FS  ", 4, &2_822_400u32.to_be_bytes());
    let chnl = ck(b"CHNL", 2, &1u16.to_be_bytes());
    // PROP sub-chunks that claim nearly 2^64 bytes, as the first and as a later entry
    for huge in [u64::MAX, u64::MAX - 11, u64::MAX / 2, usize::MAX as u64 - 3] {
        let mut prop = b"SND ".to_vec();
        prop.extend(fs.clone());
        prop.extend(ck(b"JUNK", huge, b"abcd"));
        prop.extend(chnl.clone());
        let (mut rate, mut ch) = (0, 0);
        assert!(dsd::prop(&prop, &mut rate, &mut ch).is_ok());
        assert_eq!(rate, 2_822_400);
        let mut first = b"SND ".to_vec();
        first.extend(ck(b"FS  ", huge, &2_822_400u32.to_be_bytes()));
        assert!(dsd::prop(&first, &mut rate, &mut ch).is_ok());
    }
    // a whole file: a top-level chunk whose size would wrap the read position back to the start
    let mut prop = b"SND ".to_vec();
    prop.extend(fs);
    prop.extend(chnl);
    for size in [u64::MAX, u64::MAX - 12, u64::MAX - 40] {
        let body = [b"DSD ".to_vec(), ck(b"PROP", prop.len() as u64, &prop), ck(b"JUNK", size, &[0; 16]), ck(b"DSD ", 64, &[0x69; 64])].concat();
        let f = save("hostile.dff", &[b"FRM8".to_vec(), (body.len() as u64).to_be_bytes().to_vec(), body].concat());
        let started = Instant::now();
        let _ = open(&f.0); // Ok or Err, but returns
        assert!(started.elapsed() < Duration::from_secs(5), "chunk walk did not end");
    }
    // a DSD chunk longer than the file: only the bytes that exist are counted
    let body = [b"DSD ".to_vec(), ck(b"PROP", prop.len() as u64, &prop), ck(b"DSD ", 1 << 40, &[0x69; 4096])].concat();
    let f = save("long.dff", &[b"FRM8".to_vec(), (body.len() as u64).to_be_bytes().to_vec(), body].concat());
    let d = open(&f.0).unwrap();
    assert_eq!(d.spec().frames, 4096 / 4);
}

#[test]
fn zero_rate_or_channels_are_refused() {
    let ok = Spec { rate: 44_100, channels: 2, bits: 16, frames: 1 };
    assert!(ok.clone().checked().is_ok());
    assert!(Spec { rate: 0, ..ok.clone() }.checked().is_err());
    assert!(Spec { channels: 0, ..ok.clone() }.checked().is_err());
    assert!(Spec { rate: u32::MAX, ..ok }.checked().is_err());
    // a DSF whose header says 0 channels
    let bits = dsd_bits(2_822_400, 1, 0.1, 1000.0, 0.5);
    let mut f = dsf(2_822_400, &bits);
    f[52..56].copy_from_slice(&0u32.to_le_bytes());
    let f = save("zero.dsf", &f);
    assert!(open(&f.0).is_err());
}

#[test]
fn decoder_panics_are_contained() {
    let r: Result<(), String> = contained("test", || panic!("a decoder bug"));
    assert!(r.is_err());
    assert_eq!(contained("test", || Ok(7)), Ok(7));
}

#[test]
fn wav_header_shapes() {
    let h = wav_header(&Spec { rate: 44_100, channels: 2, bits: 16, frames: 0 }, 400);
    assert_eq!((h.len(), &h[20..22]), (44, &[1u8, 0][..]));
    let h = wav_header(&Spec { rate: 192_000, channels: 2, bits: 24, frames: 0 }, 600);
    assert_eq!((h.len(), &h[20..22]), (68, &[0xfeu8, 0xff][..]));
    assert_eq!(u32::from_le_bytes(h[28..32].try_into().unwrap()), 192_000 * 6);
    assert_eq!(u32::from_le_bytes(h[64..68].try_into().unwrap()), 600);
}

// ---------------------------------------------------------------- the real HTTP proxy, as the player uses it
fn get(url: &str, range: Option<&str>) -> (u16, Vec<(String, String)>, Vec<u8>, f64) {
    let rest = url.strip_prefix("http://").unwrap();
    let (host, path) = rest.split_at(rest.find('/').unwrap());
    let t0 = Instant::now();
    let mut c = TcpStream::connect(host).unwrap();
    let r = range.map(|r| format!("Range: {r}\r\n")).unwrap_or_default();
    c.write_all(format!("GET {path} HTTP/1.1\r\nHost: {host}\r\n{r}\r\n").as_bytes()).unwrap();
    let mut rd = BR::new(c);
    let mut line = String::new();
    rd.read_line(&mut line).unwrap();
    let status: u16 = line.split_whitespace().nth(1).unwrap().parse().unwrap();
    let mut hs = Vec::new();
    loop {
        let mut h = String::new();
        rd.read_line(&mut h).unwrap();
        if h.trim().is_empty() { break; }
        let (k, v) = h.split_once(':').unwrap();
        hs.push((k.trim().to_ascii_lowercase(), v.trim().to_string()));
    }
    let len: usize = hs.iter().find(|h| h.0 == "content-length").map(|h| h.1.parse().unwrap()).unwrap_or(0);
    let mut body = vec![0u8; len.min(1)];
    if len > 0 { rd.read_exact(&mut body[..1]).unwrap(); }
    let ttfb = t0.elapsed().as_secs_f64() * 1000.0;
    let mut more = vec![0u8; len.saturating_sub(1)];
    rd.read_exact(&mut more).unwrap();
    body.extend(more);
    (status, hs, body, ttfb)
}
fn hdr<'a>(hs: &'a [(String, String)], k: &str) -> &'a str { hs.iter().find(|h| h.0 == k).map(|h| h.1.as_str()).unwrap_or("") }

#[test]
fn proxy_serves_ranges_of_decoded_files() {
    // a 60 s 24-bit / 96 kHz ALAC song, a 30 s APE (High), a 30 s WavPack, a 30 s DSD64
    let long = sine(96_000, 2, 96_000 * 60, 997.0, 0.5, 24);
    let m4a = save("long.m4a", &alac_m4a(96_000, 2, 24, &long));
    let p16 = sine(44_100, 2, 44_100 * 30, 440.0, 0.5, 16);
    let ape = save("long.ape", &oxideav_ape::encode_wav(&wav_bytes(44_100, 2, 16, &p16), oxideav_ape::CompressionLevel::High).unwrap());
    let wv = save("long.wv", &wavicle::encode_int(wavicle::EncodeParams { channels: 2, sample_rate: 44_100, bits_per_sample: 16 }, &p16).unwrap());
    let dsd = save("long.dsf", &dsf(2_822_400, &dsd_bits(2_822_400, 2, 30.0, 1000.0, 0.5)));
    for f in [&m4a, &ape, &wv, &dsd] {
        let url = crate::stream::publish_decoded(f.0.clone()).unwrap();
        assert_eq!(url, crate::stream::publish_decoded(f.0.clone()).unwrap(), "same file, same token");
        // what the decoder produces for the whole file
        let mut s = open(&f.0).unwrap();
        let (h, data) = layout(s.spec());
        let size = h.len() as u64 + data;
        let mut whole = Vec::new();
        write_range(s.as_mut(), 0, size - 1, &mut whole).unwrap();
        // the player's first request (capped at 1 MB here to keep the test quick)
        let (st, hs, body, ttfb0) = get(&url, Some("bytes=0-1048575"));
        assert_eq!(st, 206);
        assert_eq!(hdr(&hs, "content-type"), "audio/wav");
        assert_eq!(hdr(&hs, "content-range"), format!("bytes 0-1048575/{size}"));
        assert!(body == whole[..body.len()]);
        // a seek to ~70 % (odd offset on purpose)
        let a = size * 7 / 10 + 3;
        let (st, hs, body, ttfb1) = get(&url, Some(&format!("bytes={a}-{}", a + 1_048_575)));
        assert_eq!(st, 206);
        assert_eq!(hdr(&hs, "accept-ranges"), "bytes");
        assert!(body == whole[a as usize..a as usize + body.len()], "seeked bytes differ");
        // the last bytes, and an unsatisfiable range
        let (st, _, body, _) = get(&url, Some("bytes=-100"));
        assert_eq!((st, &body[..]), (206, &whole[whole.len() - 100..]));
        let (st, _, _, _) = get(&url, Some(&format!("bytes={size}-")));
        assert_eq!(st, 416);
        eprintln!("[ttfb] {:>4}: first audio byte {:.1} ms, after a seek {:.1} ms", f.0.extension().unwrap().to_string_lossy(), ttfb0, ttfb1);
    }
    // a whole-file GET without Range (200 + Content-Length), checked byte for byte against the source PCM
    let url = crate::stream::publish_decoded(wv.0.clone()).unwrap();
    let (st, hs, body, _) = get(&url, None);
    assert_eq!(st, 200);
    assert_eq!(hdr(&hs, "content-length"), body.len().to_string());
    let mut pcm = Vec::new();
    for s in &p16 { pcm.extend_from_slice(&(*s as i16).to_le_bytes()); }
    assert!(body[44..] == pcm[..], "the served WAV is the original audio");
}

/// Decode speed per format, for the report: `cargo test --release decode_speed -- --ignored --nocapture`.
#[test]
#[ignore]
fn decode_speed() {
    let p24 = sine(96_000, 2, 96_000 * 30, 997.0, 0.5, 24);
    let p16 = sine(44_100, 2, 44_100 * 30, 440.0, 0.5, 16);
    let files = [
        save("s.m4a", &alac_m4a(96_000, 2, 24, &p24)),
        save("s.aiff", &aiff(96_000, 2, 24, &p24)),
        save("s.wv", &wavicle::encode_int(wavicle::EncodeParams { channels: 2, sample_rate: 96_000, bits_per_sample: 24 }, &p24).unwrap()),
        save("s.ape", &oxideav_ape::encode_wav(&wav_bytes(44_100, 2, 16, &p16), oxideav_ape::CompressionLevel::ExtraHigh).unwrap()),
        save("s.dsf", &dsf(2_822_400, &dsd_bits(2_822_400, 2, 30.0, 1000.0, 0.5))),
    ];
    for f in &files {
        let t = Instant::now();
        let mut s = open(&f.0).unwrap();
        let mut out = Vec::new();
        s.read(&mut out).unwrap();
        let first = t.elapsed().as_secs_f64() * 1000.0;
        while s.read(&mut out).unwrap() {}
        let secs = t.elapsed().as_secs_f64();
        eprintln!("[speed] {:>4}: open + first chunk {:.2} ms; 30 s decoded in {:.0} ms = {:.0}x real time", f.0.extension().unwrap().to_string_lossy(), first, secs * 1000.0, 30.0 / secs);
    }
}
