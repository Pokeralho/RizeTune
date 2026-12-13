//! Instant playback for internet songs (RizeTune Local, PC): instead of downloading the whole file before playing,
//! the player streams it through a tiny HTTP proxy on 127.0.0.1. The proxy forwards the player's byte-range requests to
//! YouTube in ≤ 4 MB pieces (big single requests get throttled), and adds the CORS headers the Web Audio graph needs.
//! Only tokens minted by `yt_stream` are served — the proxy can't be pointed at arbitrary URLs.

use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::time::Duration;

/// A token points at an upstream URL (internet songs) or at a file on disk (the user's own folders).
/// `decode`: a file the webview can't play (ALAC, AIFF, WavPack, APE, DSD), served as a WAV stream by decode.rs.
struct Entry { url: String, file: Option<std::path::PathBuf>, mime: String, at: u64, decode: bool }
static TOKENS: OnceLock<Mutex<HashMap<String, Entry>>> = OnceLock::new();
static PORT: OnceLock<u16> = OnceLock::new();
const PIECE: u64 = 4 * 1024 * 1024;

/// A poisoned lock (a panicking thread) never takes the proxy down.
fn tokens() -> MutexGuard<'static, HashMap<String, Entry>> {
    TOKENS.get_or_init(|| Mutex::new(HashMap::new())).lock().unwrap_or_else(|e| e.into_inner())
}
/// One HTTP agent with timeouts: a stalled upstream connection gives up instead of pinning a thread forever.
fn agent() -> &'static ureq::Agent {
    static A: OnceLock<ureq::Agent> = OnceLock::new();
    A.get_or_init(|| ureq::AgentBuilder::new().timeout_connect(Duration::from_secs(10)).timeout_read(Duration::from_secs(25)).build())
}
/// WebKitGTK (GStreamer) opens many parallel range requests while seeking: cap the worker threads.
static ACTIVE: AtomicUsize = AtomicUsize::new(0);
const MAX_ACTIVE: usize = 48;
fn now() -> u64 { std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0) }

/// Start the proxy once; returns its port.
pub fn port() -> Result<u16, String> {
    if let Some(p) = PORT.get() { return Ok(*p); }
    let l = TcpListener::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
    let p = l.local_addr().map_err(|e| e.to_string())?.port();
    std::thread::spawn(move || {
        for mut c in l.incoming().flatten() {
            if ACTIVE.fetch_add(1, Ordering::SeqCst) >= MAX_ACTIVE {
                ACTIVE.fetch_sub(1, Ordering::SeqCst);
                let _ = c.write_all(b"HTTP/1.1 503 Busy\r\nRetry-After: 1\r\nContent-Length: 0\r\n\r\n");
                continue;
            }
            std::thread::spawn(move || { let _ = serve(c); ACTIVE.fetch_sub(1, Ordering::SeqCst); });
        }
    });
    let _ = PORT.set(p);
    Ok(*PORT.get().unwrap())
}

/// Register a resolved media URL under a random token → the local URL the player can use.
pub fn publish(url: String, mime: &str) -> Result<String, String> {
    let port = port()?;
    let mut rnd = [0u8; 16];
    getrandom(&mut rnd);
    let tok: String = rnd.iter().map(|b| format!("{b:02x}")).collect();
    let mut t = tokens();
    t.retain(|_, e| now() - e.at < 6 * 3600); // googlevideo links last ~6 h
    t.insert(tok.clone(), Entry { url, file: None, mime: mime.into(), at: now(), decode: false });
    Ok(format!("http://127.0.0.1:{port}/s/{tok}"))
}

/// Same, for a file on disk (already checked against the allowed folders). The same file reuses its token.
pub fn publish_file(path: std::path::PathBuf, mime: &str) -> Result<String, String> { publish_path(path, mime, false) }

/// A file on disk that is decoded on the fly (see decode.rs): the player gets a seekable WAV stream.
pub fn publish_decoded(path: std::path::PathBuf) -> Result<String, String> { publish_path(path, "audio/wav", true) }

fn publish_path(path: std::path::PathBuf, mime: &str, decode: bool) -> Result<String, String> {
    let port = port()?;
    let mut t = tokens();
    if let Some((k, _)) = t.iter().find(|(_, e)| e.file.as_ref() == Some(&path) && e.decode == decode) { return Ok(format!("http://127.0.0.1:{port}/s/{k}")); }
    let mut rnd = [0u8; 16];
    getrandom(&mut rnd);
    let tok: String = rnd.iter().map(|b| format!("{b:02x}")).collect();
    t.insert(tok.clone(), Entry { url: String::new(), file: Some(path), mime: mime.into(), at: now(), decode });
    Ok(format!("http://127.0.0.1:{port}/s/{tok}"))
}

/// Serve a local file with full Range support (200 for the whole file, 206 for a slice).
fn serve_file(c: &mut TcpStream, path: &std::path::Path, mime: &str, range: Option<&str>, head: bool, cors: &str) -> std::io::Result<()> {
    use std::io::{Seek, SeekFrom};
    let Ok(mut f) = std::fs::File::open(path) else {
        return c.write_all(format!("HTTP/1.1 404 Not Found\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes());
    };
    let size = f.metadata()?.len();
    let Some((a, b, partial)) = byte_range(range, size) else {
        return c.write_all(format!("HTTP/1.1 416 Range Not Satisfiable\r\n{cors}Content-Range: bytes */{size}\r\nContent-Length: 0\r\n\r\n").as_bytes());
    };
    let n = b - a + 1;
    let status = if partial { format!("206 Partial Content\r\nContent-Range: bytes {a}-{b}/{size}") } else { "200 OK".to_string() };
    c.write_all(format!("HTTP/1.1 {status}\r\n{cors}Content-Type: {mime}\r\nAccept-Ranges: bytes\r\nContent-Length: {n}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").as_bytes())?;
    if head { return Ok(()); }
    f.seek(SeekFrom::Start(a))?;
    std::io::copy(&mut f.take(n), c)?;
    c.flush()
}

/// A "Range: bytes=…" header against a resource of `size` bytes → (first, last, partial?); `None` = not satisfiable.
pub(crate) fn byte_range(range: Option<&str>, size: u64) -> Option<(u64, u64, bool)> {
    let spec = range.and_then(|r| r.strip_prefix("bytes=")).and_then(|r| r.split(',').next()).and_then(|r| r.trim().split_once('-'));
    let (a, b, partial) = match spec {
        Some(("", n)) => { let n = n.trim().parse::<u64>().unwrap_or(0).min(size); (size - n, size.saturating_sub(1), true) }
        Some((a, b)) => { let a = a.trim().parse::<u64>().unwrap_or(0); (a, b.trim().parse::<u64>().ok().unwrap_or(size.saturating_sub(1)).min(size.saturating_sub(1)), true) }
        None => (0, size.saturating_sub(1), false),
    };
    (size > 0 && a <= b && a < size).then_some((a, b, partial))
}

fn getrandom(buf: &mut [u8]) {
    // std's RandomState is seeded from the OS RNG per instance: two fresh hashers give 128 unpredictable bits
    use std::hash::{BuildHasher, Hasher};
    for chunk in buf.chunks_mut(8) {
        let mut h = std::collections::hash_map::RandomState::new().build_hasher();
        h.write_u64(now());
        let v = h.finish().to_le_bytes();
        chunk.copy_from_slice(&v[..chunk.len()]);
    }
}

fn serve(mut c: TcpStream) -> std::io::Result<()> {
    c.set_read_timeout(Some(Duration::from_secs(30)))?;
    c.set_write_timeout(Some(Duration::from_secs(30)))?; // the player went away mid-song
    let mut rd = BufReader::new(c.try_clone()?);
    let mut first = String::new();
    rd.read_line(&mut first)?;
    let mut range: Option<String> = None;
    loop {
        let mut h = String::new();
        if rd.read_line(&mut h)? == 0 || h == "\r\n" || h == "\n" { break; }
        if let Some((k, v)) = h.split_once(':') { if k.eq_ignore_ascii_case("range") { range = Some(v.trim().to_string()); } }
    }
    let mut parts = first.split_whitespace();
    let (method, path) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""));
    let cors = "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Allow-Headers: Range\r\nAccess-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n";
    if method == "OPTIONS" { return c.write_all(format!("HTTP/1.1 204 No Content\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes()); }
    let tok = path.strip_prefix("/s/").unwrap_or("");
    let Some((url, file, mime, decode)) = tokens().get(tok).map(|e| (e.url.clone(), e.file.clone(), e.mime.clone(), e.decode)) else {
        return c.write_all(format!("HTTP/1.1 404 Not Found\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes());
    };
    if let (Some(p), true) = (&file, decode) { return crate::decode::serve(&mut c, p, range.as_deref(), method == "HEAD", cors); }
    if let Some(p) = file { return serve_file(&mut c, &p, &mime, range.as_deref(), method == "HEAD", cors); }
    // Range forms: "bytes=N-" (open ended, the usual one), "bytes=N-M", "bytes=-N" (last N bytes: MP4 index probes on Linux),
    // or none at all. Each answer is one ≤ 4 MB piece; the player asks for the next one as it plays.
    let spec = range.as_deref().and_then(|r| r.strip_prefix("bytes=")).and_then(|r| r.split(',').next()).map(str::trim);
    let (up_range, start_hint) = match spec.and_then(|r| r.split_once('-')) {
        Some(("", n)) => match n.trim().parse::<u64>() { Ok(n) if n > 0 => (format!("bytes=-{}", n.min(PIECE)), None), _ => (format!("bytes=0-{}", PIECE - 1), Some(0)) },
        Some((a, b)) => {
            let a: u64 = a.trim().parse().unwrap_or(0);
            let end = b.trim().parse::<u64>().ok().map(|e| e.min(a + PIECE - 1)).unwrap_or(a + PIECE - 1);
            (format!("bytes={a}-{end}"), Some(a))
        }
        None => (format!("bytes=0-{}", PIECE - 1), Some(0)),
    };
    let up = agent().get(&url)
        .set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0")
        .set("Range", &up_range)
        .call();
    let up = match up {
        Ok(r) => r,
        Err(ureq::Error::Status(416, _)) => return c.write_all(format!("HTTP/1.1 416 Range Not Satisfiable\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes()),
        Err(e) => {
            let code = if let ureq::Error::Status(s, _) = e { s } else { 502 };
            return c.write_all(format!("HTTP/1.1 {code} Upstream\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes());
        }
    };
    let len = up.header("Content-Length").and_then(|v| v.parse::<u64>().ok());
    // "bytes a-b/total" (total may be "*"); an upstream that ignored Range answers 200 with the whole file
    let cr = up.header("Content-Range").and_then(|v| v.strip_prefix("bytes ")).and_then(|v| {
        let (span, total) = v.split_once('/')?;
        let (a, b) = span.split_once('-')?;
        Some((a.trim().parse::<u64>().ok()?, b.trim().parse::<u64>().ok()?, total.trim().parse::<u64>().ok()))
    });
    let mut body = up.into_reader();
    let (first, last, total) = match (cr, len) {
        (Some((a, b, t)), _) => (a, b, t.or(len.map(|l| a + l))),
        (None, Some(l)) if l > 0 => {
            // whole file: skip to where the player asked, then serve one piece
            let from = start_hint.unwrap_or(0).min(l - 1);
            std::io::copy(&mut (&mut body).take(from), &mut std::io::sink())?;
            (from, (from + PIECE - 1).min(l - 1), Some(l))
        }
        _ => return c.write_all(format!("HTTP/1.1 502 Upstream\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes()),
    };
    let n = last - first + 1;
    let total = total.map(|t| t.to_string()).unwrap_or_else(|| "*".into());
    c.write_all(format!("HTTP/1.1 206 Partial Content\r\n{cors}Content-Type: {mime}\r\nAccept-Ranges: bytes\r\nContent-Range: bytes {first}-{last}/{total}\r\nContent-Length: {n}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").as_bytes())?;
    if method == "HEAD" { return Ok(()); }
    std::io::copy(&mut body.take(n), &mut c)?;
    c.flush()
}
