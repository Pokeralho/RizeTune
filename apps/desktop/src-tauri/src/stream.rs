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
struct Entry { url: String, file: Option<std::path::PathBuf>, mime: String, at: u64, decode: bool, opens: u64 }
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
/// The proxy only ever needs the request line and Range: anything bigger is not our player.
const HEAD_MAX: u64 = 8192;
const HEADERS_MAX: usize = 64;
/// googlevideo links last ~6 h. File tokens never expire by age (a paused song must still seek hours later),
/// only the least recently used ones go once there are this many.
const URL_TTL: u64 = 6 * 3600;
const FILES_MAX: usize = 4096;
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
            // a panic while serving (a decoder on a damaged file) ends this request only, and the slot is given back
            std::thread::spawn(move || {
                let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| serve(c)));
                ACTIVE.fetch_sub(1, Ordering::SeqCst);
            });
        }
    });
    let _ = PORT.set(p);
    Ok(*PORT.get().unwrap())
}

/// Register a resolved media URL under a random token → the local URL the player can use. `opens`: when the link starts to answer.
pub fn publish(url: String, mime: &str, opens: u64) -> Result<String, String> {
    let port = port()?;
    let mut rnd = [0u8; 16];
    getrandom(&mut rnd);
    let tok: String = rnd.iter().map(|b| format!("{b:02x}")).collect();
    let mut t = tokens();
    prune(&mut t, now());
    t.insert(tok.clone(), Entry { url, file: None, mime: mime.into(), at: now(), decode: false, opens: opens.min(now() + 15) });
    Ok(format!("http://127.0.0.1:{port}/s/{tok}"))
}

/// Same, for a file on disk (already checked against the allowed folders). The same file reuses its token.
pub fn publish_file(path: std::path::PathBuf, mime: &str) -> Result<String, String> { publish_path(path, mime, false) }

/// A file on disk that is decoded on the fly (see decode.rs): the player gets a seekable WAV stream.
pub fn publish_decoded(path: std::path::PathBuf) -> Result<String, String> { publish_path(path, "audio/wav", true) }

fn publish_path(path: std::path::PathBuf, mime: &str, decode: bool) -> Result<String, String> {
    let port = port()?;
    let mut t = tokens();
    if let Some((k, e)) = t.iter_mut().find(|(_, e)| e.file.as_ref() == Some(&path) && e.decode == decode) {
        e.at = now();
        return Ok(format!("http://127.0.0.1:{port}/s/{k}"));
    }
    prune(&mut t, now());
    let mut rnd = [0u8; 16];
    getrandom(&mut rnd);
    let tok: String = rnd.iter().map(|b| format!("{b:02x}")).collect();
    t.insert(tok.clone(), Entry { url: String::new(), file: Some(path), mime: mime.into(), at: now(), decode, opens: 0 });
    Ok(format!("http://127.0.0.1:{port}/s/{tok}"))
}

/// Drop expired internet links, and the least recently used file tokens beyond `FILES_MAX`.
fn prune(t: &mut HashMap<String, Entry>, now: u64) {
    t.retain(|_, e| e.file.is_some() || now.saturating_sub(e.at) < URL_TTL);
    let files = t.values().filter(|e| e.file.is_some()).count();
    if files >= FILES_MAX {
        let mut ats: Vec<u64> = t.values().filter(|e| e.file.is_some()).map(|e| e.at).collect();
        ats.sort_unstable();
        let cut = ats[files - FILES_MAX / 2]; // keep the newer half: pruning stays rare
        t.retain(|_, e| e.file.is_none() || e.at >= cut);
    }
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

/// Request line + Range header, within `HEAD_MAX` bytes and `HEADERS_MAX` lines (`None` past either).
fn read_head(rd: &mut impl BufRead) -> std::io::Result<Option<(String, Option<String>)>> {
    let mut rd = rd.take(HEAD_MAX);
    let mut first = String::new();
    rd.read_line(&mut first)?;
    if !first.ends_with('\n') { return Ok(None); } // cut off by the cap (or the client gave up)
    let mut range: Option<String> = None;
    for _ in 0..=HEADERS_MAX {
        let mut h = String::new();
        if rd.read_line(&mut h)? == 0 { return Ok(None); }
        if h == "\r\n" || h == "\n" { return Ok(Some((first, range))); }
        if let Some((k, v)) = h.split_once(':') { if k.eq_ignore_ascii_case("range") { range = Some(v.trim().to_string()); } }
    }
    Ok(None)
}

fn ask(url: &str, range: &str) -> Result<ureq::Response, Box<ureq::Error>> {
    agent().get(url).set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0").set("Range", range).call().map_err(Box::new)
}
/// The piece of a resolved link that starts at `from` (a song being saved).
pub(crate) fn piece(url: &str, from: u64) -> Result<ureq::Response, Box<ureq::Error>> { ask(url, &format!("bytes={from}-{}", from + PIECE - 1)) }

/// The page around YouTube's official player (ytframe.html): an address of its own gives the player a page to answer to,
/// and keeps YouTube's script out of the app's page.
pub fn frame() -> Result<String, String> { Ok(format!("http://127.0.0.1:{}/yt", port()?)) }

/// The player asks an app to say who it is: `https://<app id>` as the referrer (YouTube's "required minimum functionality").
/// The address of `frame` is the same on every PC and says nothing, so most labels' videos refuse it (error 150).
/// Windows only: WebKitGTK has no way to set it, and there the player keeps to the videos that accept any page.
#[cfg(windows)]
pub fn name_player(win: &tauri::WebviewWindow) -> tauri::Result<()> {
    use webview2_com::{take_pwstr, Microsoft::Web::WebView2::Win32::*, WebResourceRequestedEventHandler};
    use windows::core::{w, Interface, HSTRING, PWSTR};
    let me = HSTRING::from(format!("https://{}/", tauri::Manager::config(win).identifier));
    win.with_webview(move |v| {
        let set = || unsafe {
            let web: ICoreWebView2_22 = v.controller().CoreWebView2()?.cast()?;
            web.AddWebResourceRequestedFilterWithRequestSourceKinds(w!("https://www.youtube-nocookie.com/embed/*"), COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL, COREWEBVIEW2_WEB_RESOURCE_REQUEST_SOURCE_KINDS_ALL)?;
            web.add_WebResourceRequested(&WebResourceRequestedEventHandler::create(Box::new(move |_, args| {
                let Some(args) = args else { return Ok(()) };
                let (request, mut from) = (args.Request()?, PWSTR::null());
                let mut uri = PWSTR::null();
                request.Uri(&mut uri)?;
                if !take_pwstr(uri).starts_with("https://www.youtube-nocookie.com/embed/") { return Ok(()) } // the app's own pages come by here too
                let headers = request.Headers()?;
                // only the request our own page makes: the player's others already name the player
                if headers.GetHeader(w!("Referer"), &mut from).is_ok() && take_pwstr(from).starts_with("http://127.0.0.1:") { headers.SetHeader(w!("Referer"), &me)?; }
                Ok(())
            })), &mut 0)
        };
        if let Err(e) = set() { eprintln!("[rizetune] player oficial sem identificação ({e})"); } // an old WebView2: fewer songs play in it
    })
}

fn serve(mut c: TcpStream) -> std::io::Result<()> {
    c.set_read_timeout(Some(Duration::from_secs(30)))?;
    c.set_write_timeout(Some(Duration::from_secs(30)))?; // the player went away mid-song
    let Some((first, range)) = read_head(&mut BufReader::new(c.try_clone()?))? else {
        return c.write_all(b"HTTP/1.1 431 Request Header Fields Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    };
    let mut parts = first.split_whitespace();
    let (method, path) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""));
    let cors = "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Allow-Headers: Range\r\nAccess-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n";
    if method == "OPTIONS" { return c.write_all(format!("HTTP/1.1 204 No Content\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes()); }
    if path == "/yt" {
        let page = include_str!("ytframe.html");
        return c.write_all(format!("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nReferrer-Policy: strict-origin-when-cross-origin\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{page}", page.len()).as_bytes());
    }
    let tok = path.strip_prefix("/s/").unwrap_or("");
    let hit = tokens().get_mut(tok).map(|e| {
        if e.file.is_some() { e.at = now(); } // in use: last to be pruned
        (e.url.clone(), e.file.clone(), e.mime.clone(), e.decode, e.opens)
    });
    let Some((url, file, mime, decode, opens)) = hit else {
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
    let up = loop {
        let r = ask(&url, &up_range);
        // a link made a moment ago is refused until it opens: a little patience, instead of an error and a new link that would wait as long
        if !(matches!(&r, Err(e) if matches!(**e, ureq::Error::Status(403, _))) && now() <= opens + 1) { break r; }
        std::thread::sleep(Duration::from_millis(300));
    };
    let up = match up {
        Ok(r) => r,
        Err(e) if matches!(*e, ureq::Error::Status(416, _)) => return c.write_all(format!("HTTP/1.1 416 Range Not Satisfiable\r\n{cors}Content-Length: 0\r\n\r\n").as_bytes()),
        Err(e) => {
            let code = if let ureq::Error::Status(s, _) = *e { s } else { 502 };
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn request_head_is_bounded() {
        let ok = read_head(&mut Cursor::new(b"GET /s/abc HTTP/1.1\r\nHost: x\r\nRange: bytes=5-\r\n\r\n".to_vec())).unwrap();
        assert_eq!(ok, Some(("GET /s/abc HTTP/1.1\r\n".to_string(), Some("bytes=5-".to_string()))));
        // a request line with no end, a flood of headers, or one endless header: refused without reading it all
        assert_eq!(read_head(&mut Cursor::new(vec![b'A'; 1 << 20])).unwrap(), None);
        let many = format!("GET / HTTP/1.1\r\n{}\r\n", "X: y\r\n".repeat(HEADERS_MAX + 1));
        assert_eq!(read_head(&mut Cursor::new(many.into_bytes())).unwrap(), None);
        let long = format!("GET / HTTP/1.1\r\nX: {}\r\n\r\n", "y".repeat(HEAD_MAX as usize));
        assert_eq!(read_head(&mut Cursor::new(long.into_bytes())).unwrap(), None);
        // a client that hangs up before the blank line
        assert_eq!(read_head(&mut Cursor::new(b"GET / HTTP/1.1\r\nHost: x\r\n".to_vec())).unwrap(), None);
    }

    /// The first seconds of a new link: refused, then served. The player must only see the song.
    #[test]
    fn a_link_that_opens_in_a_moment_is_waited_for() {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let up = format!("http://{}/a", l.local_addr().unwrap());
        std::thread::spawn(move || for (i, mut c) in l.incoming().flatten().enumerate() {
            read_head(&mut BufReader::new(c.try_clone().unwrap())).unwrap();
            let _ = c.write_all(if i % 3 < 2 { &b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"[..] } else { b"HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-3/4\r\nContent-Length: 4\r\nConnection: close\r\n\r\nsong" });
        });
        let ask = |u: &str| ureq::get(u).set("Range", "bytes=0-").call().map(|r| r.into_string().unwrap()).map_err(|e| e.into_response().map(|r| r.status()));
        assert_eq!(ask(&publish(up.clone(), "audio/webm", now() + 3).unwrap()), Ok("song".to_string()));
        assert_eq!(ask(&publish(up, "audio/webm", 0).unwrap()), Err(Some(403))); // an old link that is refused is refused at once
    }

    fn entry(file: bool, at: u64) -> Entry {
        Entry { url: String::new(), file: file.then(|| std::path::PathBuf::from("x")), mime: String::new(), at, decode: false, opens: 0 }
    }

    #[test]
    fn file_tokens_outlive_internet_links() {
        let now = 100_000u64;
        let mut t = HashMap::new();
        t.insert("old-url".into(), entry(false, now - URL_TTL - 1));
        t.insert("new-url".into(), entry(false, now - 10));
        t.insert("old-file".into(), entry(true, 0)); // a song paused for a day still plays
        t.insert("future".into(), entry(false, now + 50)); // clock went back: no underflow
        prune(&mut t, now);
        assert!(!t.contains_key("old-url"));
        assert!(t.contains_key("new-url") && t.contains_key("old-file") && t.contains_key("future"));
        // too many files: the least recently used go, the recent ones stay
        for i in 0..FILES_MAX as u64 { t.insert(format!("f{i}"), entry(true, 10 + i)); }
        prune(&mut t, now);
        let files = t.values().filter(|e| e.file.is_some()).count();
        assert!(files <= FILES_MAX / 2 + 1, "{files}");
        assert!(t.contains_key(&format!("f{}", FILES_MAX - 1)) && !t.contains_key("old-file"));
    }
}
