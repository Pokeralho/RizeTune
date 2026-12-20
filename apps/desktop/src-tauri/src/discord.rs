//! Discord Rich Presence ("Ouvindo RizeTune") over the Discord client's local IPC, with no SDK.
//!
//! Protocol: the Discord app listens on `\\.\pipe\discord-ipc-N` (Windows) or a `discord-ipc-N` unix socket
//! (N = 0..9). Every frame is `u32 LE opcode` + `u32 LE length` + JSON. We send the handshake (op 0)
//! `{"v":1,"client_id":…}`, Discord answers with a READY frame, then each `SET_ACTIVITY` (op 1) gets one reply
//! carrying the same nonce. Discord may send PING (op 3, answered with PONG op 4) or CLOSE (op 2, e.g. a bad
//! client id). When our process exits the pipe closes and Discord removes the activity by itself.
//!
//! One background thread owns the connection: the Tauri commands only store the wanted state and wake it, so
//! the UI never waits on Discord. Discord rate-limits SET_ACTIVITY (about 5 per 20 s): updates are coalesced
//! (only the latest state is ever sent), at most one every `min_gap`, except a song change, which goes out at
//! once while the 20 s budget allows. Discord not running / closed / restarted: retry with a 5 s → 60 s backoff.
//!
//! Privacy: only an activity built from title / artist / album / a public https cover / a public https link is
//! ever forwarded; `sanitize` drops every other field and anything that is not an https URL or an asset key.

use serde_json::{json, Map, Value};
use std::collections::VecDeque;
use std::io::{Read, Write};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

/// The Discord application id RizeTune ships with. Empty: the user pastes their own in Ajustes > Discord
/// (see docs/DISCORD.md). An application id is public information, not a secret.
pub const DEFAULT_CLIENT_ID: &str = "";
/// Rich Presence art asset uploaded to the Discord application (packages/brand/icon-1024.png).
pub const LOGO_ASSET: &str = "rizetune";

const OP_HANDSHAKE: u32 = 0;
const OP_FRAME: u32 = 1;
const OP_CLOSE: u32 = 2;
const OP_PING: u32 = 3;
const OP_PONG: u32 = 4;
const MAX_FRAME: u32 = 64 * 1024;
const TEXT_MAX: usize = 128; // details / state / large_text / small_text
const IMAGE_MAX: usize = 256; // asset key or external image URL
const LABEL_MAX: usize = 32; // button label
const URL_MAX: usize = 512; // button URL

// ---------------------------------------------------------------- activity sanitizing
fn utf16_len(s: &str) -> usize { s.chars().map(char::len_utf16).sum() }

/// Discord's text limits: 2..=max UTF-16 units. Longer text ends in "…"; a 1-char title is padded.
pub fn clip(s: &str, max: usize) -> Option<String> {
    let s: String = s.chars().filter(|c| !c.is_control()).collect();
    let s = s.trim();
    if s.is_empty() { return None; }
    let mut out = String::new();
    if utf16_len(s) > max {
        let mut n = 0;
        for c in s.chars() {
            if n + c.len_utf16() > max - 1 { break; }
            n += c.len_utf16();
            out.push(c);
        }
        out = out.trim_end().to_string();
        out.push('…');
    } else {
        out.push_str(s);
    }
    while utf16_len(&out) < 2 { out.push('\u{200b}'); }
    Some(out)
}

fn https(u: &str, max: usize) -> bool {
    u.len() <= max && u.starts_with("https://") && u.len() > 8 && !u.chars().any(|c| c.is_whitespace() || c.is_control())
}
fn asset_key(k: &str) -> bool {
    !k.is_empty() && k.len() <= 32 && k.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_' || c == '-')
}
fn image(v: Option<&Value>) -> Option<String> {
    let s = v?.as_str()?.trim();
    (https(s, IMAGE_MAX) || asset_key(s)).then(|| s.to_string())
}
fn text(v: Option<&Value>, max: usize) -> Option<Value> { v.and_then(Value::as_str).and_then(|s| clip(s, max)).map(Value::String) }
fn epoch_ms(v: Option<&Value>) -> Option<i64> {
    let n = v?.as_f64()?;
    // 2001..2286 in epoch ms: rejects seconds, negatives and nonsense
    (n.is_finite() && n > 1e12 && n < 1e13).then(|| n.round() as i64)
}

/// Keep only what a "Listening" activity needs, within Discord's limits. `None` when nothing is left to show.
pub fn sanitize(a: &Value) -> Option<Value> {
    let a = a.as_object()?;
    let mut out = Map::new();
    out.insert("type".into(), json!(2)); // Listening
    out.insert("details".into(), text(a.get("details"), TEXT_MAX)?);
    if let Some(s) = text(a.get("state"), TEXT_MAX) { out.insert("state".into(), s); }
    if let Some(t) = a.get("timestamps").and_then(Value::as_object) {
        let mut ts = Map::new();
        let start = epoch_ms(t.get("start"));
        let end = epoch_ms(t.get("end")).filter(|e| start.map_or(true, |s| *e > s));
        if let Some(s) = start { ts.insert("start".into(), json!(s)); }
        if let Some(e) = end { ts.insert("end".into(), json!(e)); }
        if !ts.is_empty() { out.insert("timestamps".into(), Value::Object(ts)); }
    }
    let mut assets = Map::new();
    if let Some(x) = a.get("assets").and_then(Value::as_object) {
        if let Some(i) = image(x.get("large_image")) {
            assets.insert("large_image".into(), json!(i));
            if let Some(t) = text(x.get("large_text"), TEXT_MAX) { assets.insert("large_text".into(), t); }
        }
        if let Some(i) = image(x.get("small_image")) {
            assets.insert("small_image".into(), json!(i));
            if let Some(t) = text(x.get("small_text"), TEXT_MAX) { assets.insert("small_text".into(), t); }
        }
    }
    if !assets.contains_key("large_image") { assets.insert("large_image".into(), json!(LOGO_ASSET)); }
    out.insert("assets".into(), Value::Object(assets));
    let buttons: Vec<Value> = a.get("buttons").and_then(Value::as_array).map(|bs| bs.iter().filter_map(|b| {
        let url = b.get("url")?.as_str()?.trim();
        if !https(url, URL_MAX) { return None; }
        let label = b.get("label")?.as_str().and_then(|l| clip(l, LABEL_MAX))?;
        Some(json!({ "label": label, "url": url }))
    }).take(2).collect()).unwrap_or_default();
    if !buttons.is_empty() { out.insert("buttons".into(), Value::Array(buttons)); }
    Some(Value::Object(out))
}

/// Song identity for "send now": a new song or show/clear skips the `min_gap`.
fn song_key(a: &Option<Value>) -> Option<String> {
    a.as_ref().map(|a| format!("{}\u{1}{}", a["details"].as_str().unwrap_or(""), a["assets"]["large_text"].as_str().unwrap_or("")))
}

// ---------------------------------------------------------------- transport
trait Pipe: Read + Write + Send {}
impl<T: Read + Write + Send> Pipe for T {}

/// Where the Discord client listens. Injectable so the tests talk to a fake server, never to a real Discord.
#[derive(Clone, Debug)]
pub struct Endpoint {
    pub base: String,
    #[cfg_attr(windows, allow(dead_code))]
    pub unix_dirs: Vec<PathBuf>,
}
impl Default for Endpoint {
    fn default() -> Self {
        let mut dirs = Vec::new();
        for k in ["XDG_RUNTIME_DIR", "TMPDIR", "TMP", "TEMP"] {
            if let Some(d) = std::env::var_os(k).filter(|d| !d.is_empty()) {
                let d = PathBuf::from(d);
                // Flatpak and Snap builds of Discord put the socket in a subfolder
                dirs.push(d.join("app/com.discordapp.Discord"));
                dirs.push(d.join("snap.discord"));
                dirs.push(d);
            }
        }
        dirs.push(PathBuf::from("/tmp"));
        Endpoint { base: "discord-ipc".into(), unix_dirs: dirs }
    }
}

#[cfg(windows)]
fn open(ep: &Endpoint) -> Option<Box<dyn Pipe>> {
    (0..10).find_map(|i| {
        std::fs::OpenOptions::new().read(true).write(true)
            .open(format!(r"\\.\pipe\{}-{i}", ep.base)).ok()
            .map(|f| Box::new(f) as Box<dyn Pipe>)
    })
}
#[cfg(unix)]
fn open(ep: &Endpoint) -> Option<Box<dyn Pipe>> {
    for d in &ep.unix_dirs {
        for i in 0..10 {
            if let Ok(s) = std::os::unix::net::UnixStream::connect(d.join(format!("{}-{i}", ep.base))) {
                let _ = s.set_read_timeout(Some(Duration::from_secs(10)));
                let _ = s.set_write_timeout(Some(Duration::from_secs(10)));
                return Some(Box::new(s));
            }
        }
    }
    None
}

fn write_frame(p: &mut dyn Pipe, op: u32, body: &[u8]) -> std::io::Result<()> {
    let mut buf = Vec::with_capacity(8 + body.len());
    buf.extend_from_slice(&op.to_le_bytes());
    buf.extend_from_slice(&(body.len() as u32).to_le_bytes());
    buf.extend_from_slice(body);
    p.write_all(&buf)?;
    p.flush()
}
fn read_frame(p: &mut dyn Pipe) -> std::io::Result<(u32, Value)> {
    let mut h = [0u8; 8];
    p.read_exact(&mut h)?;
    let op = u32::from_le_bytes([h[0], h[1], h[2], h[3]]);
    let len = u32::from_le_bytes([h[4], h[5], h[6], h[7]]);
    if len > MAX_FRAME { return Err(std::io::Error::new(std::io::ErrorKind::InvalidData, "frame too large")); }
    let mut body = vec![0u8; len as usize];
    p.read_exact(&mut body)?;
    Ok((op, serde_json::from_slice(&body).unwrap_or(Value::Null)))
}

enum Fail { Io, Closed(String) }

/// Run `f` on a helper thread, giving up after `limit`. Windows named pipes have no I/O timeout, so a frozen
/// Discord would otherwise park the worker forever. A call that times out is abandoned: its thread ends when
/// Discord answers or exits (the pipe goes with it). While one is still stuck no other starts (`busy`), so a hung
/// Discord costs one parked thread, not one per retry.
fn within<T: Send + 'static>(busy: &Arc<AtomicBool>, limit: Duration, f: impl FnOnce() -> T + Send + 'static) -> Option<T> {
    if busy.swap(true, Ordering::SeqCst) { return None; }
    let (tx, rx) = std::sync::mpsc::channel();
    let b = busy.clone();
    let spawned = std::thread::Builder::new().name("discord-io".into()).spawn(move || {
        let r = f();
        b.store(false, Ordering::SeqCst);
        let _ = tx.send(r);
    });
    if spawned.is_err() { busy.store(false, Ordering::SeqCst); return None; }
    rx.recv_timeout(limit).ok()
}

/// Read until the reply we are waiting for (answering PINGs on the way).
fn await_reply(p: &mut dyn Pipe, nonce: Option<&str>) -> Result<Value, Fail> {
    for _ in 0..32 {
        let (op, v) = read_frame(p).map_err(|_| Fail::Io)?;
        match op {
            OP_PING => write_frame(p, OP_PONG, v.to_string().as_bytes()).map_err(|_| Fail::Io)?,
            OP_CLOSE => return Err(Fail::Closed(v["message"].as_str().unwrap_or("Discord recusou a conexão").chars().take(200).collect())),
            OP_FRAME if nonce.map_or(true, |n| v["nonce"].as_str() == Some(n)) => return Ok(v),
            _ => {}
        }
    }
    Err(Fail::Io)
}

fn nonce() -> String {
    use std::hash::{BuildHasher, Hasher};
    static N: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    let mut h = std::collections::hash_map::RandomState::new().build_hasher();
    h.write_u64(N.fetch_add(1, std::sync::atomic::Ordering::Relaxed));
    h.write_u128(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0));
    let a = h.finish();
    h.write_u64(a);
    let b = h.finish();
    let x = format!("{a:016x}{b:016x}");
    format!("{}-{}-4{}-a{}-{}", &x[0..8], &x[8..12], &x[13..16], &x[17..20], &x[20..32])
}

struct Conn { pipe: Box<dyn Pipe> }
impl Conn {
    fn open(ep: &Endpoint, client_id: &str) -> Result<Conn, Fail> {
        let mut pipe = open(ep).ok_or(Fail::Io)?;
        write_frame(&mut *pipe, OP_HANDSHAKE, json!({ "v": 1, "client_id": client_id }).to_string().as_bytes()).map_err(|_| Fail::Io)?;
        let ready = await_reply(&mut *pipe, None)?;
        if ready["evt"] == "ERROR" { return Err(Fail::Closed(ready["data"]["message"].as_str().unwrap_or("erro do Discord").chars().take(200).collect())); }
        Ok(Conn { pipe })
    }
    /// `Ok(Some(msg))`: Discord answered with an error for this activity (the connection is still fine).
    fn set(&mut self, activity: &Option<Value>) -> Result<Option<String>, Fail> {
        let n = nonce();
        let msg = json!({ "cmd": "SET_ACTIVITY", "args": { "pid": std::process::id(), "activity": activity }, "nonce": n });
        write_frame(&mut *self.pipe, OP_FRAME, msg.to_string().as_bytes()).map_err(|_| Fail::Io)?;
        let r = await_reply(&mut *self.pipe, Some(&n))?;
        Ok((r["evt"] == "ERROR").then(|| r["data"]["message"].as_str().unwrap_or("atividade recusada").chars().take(200).collect()))
    }
}

// ---------------------------------------------------------------- the worker
#[derive(Clone, Debug)]
pub struct Timing {
    pub min_gap: Duration,
    pub window: Duration,
    pub window_max: usize,
    pub backoff_min: Duration,
    pub backoff_max: Duration,
    /// Re-send the current state after this long without traffic: notices a restarted Discord.
    pub keepalive: Duration,
    /// Longest wait for Discord to answer a handshake or an activity before the connection is dropped.
    pub io_timeout: Duration,
}
impl Default for Timing {
    fn default() -> Self {
        Timing { min_gap: Duration::from_secs(4), window: Duration::from_secs(20), window_max: 5,
            backoff_min: Duration::from_secs(5), backoff_max: Duration::from_secs(60), keepalive: Duration::from_secs(45),
            io_timeout: Duration::from_secs(10) }
    }
}

#[derive(Default)]
struct Shared {
    enabled: bool,
    client_id: String,
    activity: Option<Value>,
    gen: u64,
    connected: bool,
    /// "not_running" | "rejected" | "activity"; `message` carries Discord's own text for the last two.
    error: Option<&'static str>,
    message: Option<String>,
    sent: u64,
    /// Discord refused the handshake (bad application id): wait for a new `configure` instead of retrying.
    rejected: bool,
    stop: bool,
}

pub struct Presence { inner: Arc<(Mutex<Shared>, Condvar)> }

impl Presence {
    pub fn new() -> Self { Self::with(Endpoint::default(), Timing::default()) }
    pub fn with(ep: Endpoint, t: Timing) -> Self {
        let inner = Arc::new((Mutex::new(Shared::default()), Condvar::new()));
        let w = inner.clone();
        let _ = std::thread::Builder::new().name("discord-rpc".into()).spawn(move || worker(w, ep, t));
        Presence { inner }
    }
    fn edit(&self, f: impl FnOnce(&mut Shared)) {
        let (m, cv) = &*self.inner;
        f(&mut m.lock().unwrap_or_else(|e| e.into_inner()));
        cv.notify_all();
    }
    pub fn configure(&self, enabled: bool, client_id: &str) {
        let id = if client_id.is_empty() { DEFAULT_CLIENT_ID } else { client_id }.to_string();
        self.edit(|s| {
            s.enabled = enabled;
            s.rejected = false; // saving the settings again retries a refused id
            if s.client_id != id { s.client_id = id; s.error = None; s.message = None; }
        });
    }
    pub fn set(&self, activity: Option<Value>) {
        let a = activity.as_ref().and_then(sanitize);
        self.edit(|s| { if s.activity != a { s.activity = a; s.gen += 1; } });
    }
    pub fn status(&self) -> Value {
        let s = self.inner.0.lock().unwrap_or_else(|e| e.into_inner());
        json!({ "enabled": s.enabled, "configured": !s.client_id.is_empty(), "defaultId": !DEFAULT_CLIENT_ID.is_empty(),
            "connected": s.connected, "error": s.error, "message": s.message, "sent": s.sent })
    }
}
impl Default for Presence { fn default() -> Self { Self::new() } }
impl Drop for Presence { fn drop(&mut self) { self.edit(|s| s.stop = true); } }

fn worker(inner: Arc<(Mutex<Shared>, Condvar)>, ep: Endpoint, t: Timing) {
    let (m, cv) = &*inner;
    let mut conn: Option<(Conn, String)> = None; // connection + the client id it was opened with
    let mut sent_gen = u64::MAX;
    let mut sent_key: Option<Option<String>> = None;
    let mut sends: VecDeque<Instant> = VecDeque::new();
    let mut last_io = Instant::now();
    let mut backoff = t.backoff_min;
    let mut next_try = Instant::now();
    let busy = Arc::new(AtomicBool::new(false));
    // clear the activity and hang up, without waiting on a Discord that stopped answering
    let hang_up = |c: Conn, clear: bool| { let _ = within(&busy, t.io_timeout, move || { let mut c = c; if clear { let _ = c.set(&None); } }); };
    let mut guard = m.lock().unwrap_or_else(|e| e.into_inner());
    loop {
        if guard.stop { break; }
        let now = Instant::now();
        let id = guard.client_id.clone();
        let wanted = guard.enabled && !id.is_empty();

        // turned off, or a different application id: clear and hang up
        if conn.as_ref().is_some_and(|(_, cid)| !wanted || *cid != id) {
            let (c, _) = conn.take().unwrap();
            drop(guard);
            hang_up(c, sent_key != Some(None));
            guard = m.lock().unwrap_or_else(|e| e.into_inner());
            guard.connected = false;
            next_try = Instant::now();
            backoff = t.backoff_min;
            continue;
        }
        if !wanted {
            guard.connected = false;
            guard = cv.wait(guard).unwrap_or_else(|e| e.into_inner());
            continue;
        }

        // connect (Discord may be closed: back off quietly)
        if conn.is_none() {
            if guard.rejected {
                guard = cv.wait(guard).unwrap_or_else(|e| e.into_inner());
                continue;
            }
            if now < next_try {
                guard = cv.wait_timeout(guard, next_try - now).unwrap_or_else(|e| e.into_inner()).0;
                continue;
            }
            drop(guard);
            let (ep2, id2) = (ep.clone(), id.clone());
            let r = within(&busy, t.io_timeout, move || Conn::open(&ep2, &id2)).unwrap_or(Err(Fail::Io));
            guard = m.lock().unwrap_or_else(|e| e.into_inner());
            match r {
                Ok(c) => {
                    conn = Some((c, id));
                    guard.connected = true;
                    guard.error = None; guard.message = None;
                    backoff = t.backoff_min;
                    sent_gen = u64::MAX; sent_key = None; // whatever Discord showed before is gone
                    last_io = Instant::now();
                }
                Err(f) => {
                    guard.connected = false;
                    match f {
                        Fail::Io => { guard.error = Some("not_running"); guard.message = None; }
                        Fail::Closed(msg) => { guard.error = Some("rejected"); guard.message = Some(msg); guard.rejected = true; }
                    }
                    next_try = Instant::now() + backoff;
                    backoff = (backoff * 2).min(t.backoff_max);
                }
            }
            continue;
        }

        // send the latest state, within Discord's rate limit
        while sends.front().is_some_and(|s| now.duration_since(*s) >= t.window) { sends.pop_front(); }
        let dirty = sent_gen != guard.gen;
        let stale = now.duration_since(last_io) >= t.keepalive;
        let key = song_key(&guard.activity);
        let urgent = sent_key.as_ref() != Some(&key);
        let gap_ok = sends.back().map_or(true, |s| now.duration_since(*s) >= t.min_gap);
        let budget = sends.len() < t.window_max;
        if (dirty || stale) && budget && (urgent || gap_ok || !dirty) {
            let activity = guard.activity.clone();
            let gen = guard.gen;
            drop(guard);
            let (c, cid) = conn.take().unwrap();
            let r = match within(&busy, t.io_timeout, move || { let mut c = c; let r = c.set(&activity); (c, r) }) {
                Some((c, r)) => { conn = Some((c, cid)); r }
                None => Err(Fail::Io), // no answer in time: treated like a closed pipe
            };
            let at = Instant::now();
            guard = m.lock().unwrap_or_else(|e| e.into_inner());
            sends.push_back(at);
            last_io = at;
            match r {
                Ok(err) => {
                    sent_gen = gen; sent_key = Some(key);
                    guard.sent += 1;
                    if let Some(msg) = err { guard.error = Some("activity"); guard.message = Some(msg); }
                    else if guard.error == Some("activity") { guard.error = None; guard.message = None; }
                }
                Err(f) => {
                    // Discord closed or restarted: reconnect now, then back off if it is really gone
                    conn = None;
                    guard.connected = false;
                    if let Fail::Closed(msg) = f { guard.error = Some("rejected"); guard.message = Some(msg); }
                    next_try = Instant::now();
                }
            }
            continue;
        }

        // sleep until something changes, the throttle opens or the keepalive is due
        let mut wake = last_io + t.keepalive;
        if dirty {
            let gap_at = sends.back().map_or(now, |s| *s + t.min_gap);
            let win_at = if budget { now } else { *sends.front().unwrap() + t.window };
            wake = wake.min(if urgent { win_at } else { gap_at.max(win_at) });
        }
        let d = wake.saturating_duration_since(now).max(Duration::from_millis(5));
        guard = cv.wait_timeout(guard, d).unwrap_or_else(|e| e.into_inner()).0;
    }
    drop(guard);
    if let Some((c, _)) = conn { hang_up(c, true); }
}

// ---------------------------------------------------------------- Tauri commands
fn valid_id(id: &str) -> bool { id.is_empty() || (id.len() >= 15 && id.len() <= 25 && id.bytes().all(|b| b.is_ascii_digit())) }

/// Show this activity (built by the web side, sanitized here). `null` clears it.
#[tauri::command]
pub fn discord_set(state: tauri::State<'_, Presence>, activity: Option<Value>) {
    state.set(activity);
}
#[tauri::command]
pub fn discord_clear(state: tauri::State<'_, Presence>) {
    state.set(None);
}
#[tauri::command]
pub fn discord_status(state: tauri::State<'_, Presence>) -> Value {
    state.status()
}
/// `client_id` empty = the id the app ships with (`DEFAULT_CLIENT_ID`, may be empty too: then it stays off).
#[tauri::command]
pub fn discord_config(state: tauri::State<'_, Presence>, enabled: bool, client_id: Option<String>) -> Result<Value, String> {
    let id = client_id.unwrap_or_default().trim().to_string();
    if !valid_id(&id) { return Err("ID do aplicativo inválido: são só números (17 a 20 dígitos)".into()); }
    state.configure(enabled, &id);
    Ok(state.status())
}

// ---------------------------------------------------------------- tests (a fake Discord on a private pipe name)
#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;

    #[test]
    fn clip_limits() {
        assert_eq!(clip("  Unravel ", 128).as_deref(), Some("Unravel"));
        assert_eq!(clip("A", 128).map(|s| utf16_len(&s)), Some(2));
        assert_eq!(clip("   ", 128), None);
        let long = "x".repeat(300);
        let c = clip(&long, 128).unwrap();
        assert_eq!(utf16_len(&c), 128);
        assert!(c.ends_with('…'));
        // never splits a surrogate pair
        let emoji = "\u{1F3B5}".repeat(100);
        let c = clip(&emoji, 128).unwrap();
        assert!(utf16_len(&c) <= 128);
    }

    #[test]
    fn sanitize_keeps_only_public_fields() {
        let a = json!({
            "type": 0, "details": "Unravel", "state": "por TK from 凛として時雨", "secret": "x",
            "timestamps": { "start": 1_700_000_000_000i64, "end": 1_700_000_240_000i64 },
            "assets": { "large_image": "C:\\Users\\me\\Music\\cover.jpg", "large_text": "Unravel", "small_image": "file:///etc/passwd" },
            "buttons": [ { "label": "Ouvir no YouTube", "url": "https://www.youtube.com/watch?v=abc" },
                         { "label": "Local", "url": "file:///C:/x.mp3" }, { "label": "B", "url": "https://a.example" }, { "label": "C", "url": "https://b.example" } ]
        });
        let s = sanitize(&a).unwrap();
        assert_eq!(s["type"], 2);
        assert!(s.get("secret").is_none());
        assert_eq!(s["assets"]["large_image"], LOGO_ASSET); // a file path never reaches Discord
        assert!(s["assets"].get("small_image").is_none());
        assert!(s["assets"].get("large_text").is_none()); // text only goes with its own image
        let b = s["buttons"].as_array().unwrap();
        assert_eq!(b.len(), 2);
        assert!(b.iter().all(|b| b["url"].as_str().unwrap().starts_with("https://")));
        assert_eq!(s["timestamps"]["end"], 1_700_000_240_000i64);
        assert!(sanitize(&json!({ "state": "no title" })).is_none());
        // seconds instead of ms, or an end before the start, are dropped
        let s = sanitize(&json!({ "details": "x y", "timestamps": { "start": 1_700_000_000, "end": 5 } })).unwrap();
        assert!(s.get("timestamps").is_none());
        let s = sanitize(&json!({ "details": "x y", "assets": { "large_image": "https://cdn-images.dzcdn.net/images/cover/1/1000x1000.jpg", "large_text": "Álbum" } })).unwrap();
        assert_eq!(s["assets"]["large_text"], "Álbum");
    }

    #[test]
    fn nonce_is_uuid_shaped() {
        let n = nonce();
        assert_eq!(n.len(), 36);
        assert_ne!(n, nonce());
    }

    // ---------------- fake Discord server
    fn uniq() -> String { format!("discord-ipc-test-{}-{}", std::process::id(), &nonce()[..8]) }

    #[cfg(windows)]
    fn listen(base: &str) -> Box<dyn FnMut() -> Box<dyn Pipe> + Send> {
        use std::os::windows::io::FromRawHandle;
        use windows::core::HSTRING;
        use windows::Win32::Storage::FileSystem::PIPE_ACCESS_DUPLEX;
        use windows::Win32::System::Pipes::*;
        let name = HSTRING::from(format!(r"\\.\pipe\{base}-0"));
        Box::new(move || unsafe {
            let h = CreateNamedPipeW(&name, PIPE_ACCESS_DUPLEX, PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT,
                PIPE_UNLIMITED_INSTANCES, 65536, 65536, 0, None);
            assert!(!h.is_invalid(), "CreateNamedPipeW failed");
            let _ = ConnectNamedPipe(h, None); // ERROR_PIPE_CONNECTED also means a client is there
            Box::new(std::fs::File::from_raw_handle(h.0 as _)) as Box<dyn Pipe>
        })
    }
    #[cfg(unix)]
    fn listen(base: &str) -> Box<dyn FnMut() -> Box<dyn Pipe> + Send> {
        let p = std::env::temp_dir().join(format!("{base}-0"));
        let _ = std::fs::remove_file(&p);
        let l = std::os::unix::net::UnixListener::bind(&p).unwrap();
        Box::new(move || Box::new(l.accept().unwrap().0) as Box<dyn Pipe>)
    }
    fn endpoint(base: &str) -> Endpoint { Endpoint { base: base.into(), unix_dirs: vec![std::env::temp_dir()] } }

    #[derive(Debug)]
    /// `Activity` carries when the fake server read the frame, taken before it replies: the worker can only stamp a
    /// send after that reply, so gaps measured here are lower bounds of the worker's own, whatever the scheduling.
    enum Ev { Hello(Value), Activity(Value, Instant), Gone }

    /// Accepts `conns` connections; each answers the handshake and then `per_conn` SET_ACTIVITY frames
    /// (None = until the client hangs up), then hangs up itself.
    fn fake_discord(base: &str, conns: usize, per_conn: Option<usize>) -> mpsc::Receiver<Ev> {
        let (tx, rx) = mpsc::channel();
        let mut accept = listen(base);
        std::thread::spawn(move || {
            for _ in 0..conns {
                let mut p = accept();
                let Ok((op, hello)) = read_frame(&mut *p) else { continue };
                assert_eq!(op, OP_HANDSHAKE);
                let _ = tx.send(Ev::Hello(hello));
                let ready = json!({ "cmd": "DISPATCH", "evt": "READY", "data": { "v": 1, "user": { "username": "fake" } }, "nonce": null });
                write_frame(&mut *p, OP_FRAME, ready.to_string().as_bytes()).unwrap();
                let mut n = 0;
                while per_conn.map_or(true, |m| n < m) {
                    let Ok((op, msg)) = read_frame(&mut *p) else { break };
                    let got = Instant::now();
                    assert_eq!(op, OP_FRAME);
                    let reply = json!({ "cmd": "SET_ACTIVITY", "data": msg["args"]["activity"], "evt": null, "nonce": msg["nonce"] });
                    write_frame(&mut *p, OP_FRAME, reply.to_string().as_bytes()).unwrap();
                    let _ = tx.send(Ev::Activity(msg, got));
                    n += 1;
                }
                drop(p);
                let _ = tx.send(Ev::Gone);
            }
        });
        rx
    }
    fn next(rx: &mpsc::Receiver<Ev>, secs: u64) -> Ev { rx.recv_timeout(Duration::from_secs(secs)).expect("fake Discord got nothing") }
    fn fast() -> Timing {
        Timing { min_gap: Duration::from_millis(300), window: Duration::from_millis(1500), window_max: 3,
            backoff_min: Duration::from_millis(50), backoff_max: Duration::from_millis(200), keepalive: Duration::from_secs(30),
            io_timeout: Duration::from_secs(2) }
    }
    fn song(title: &str) -> Value { json!({ "details": title, "state": "por Alguém", "assets": { "large_image": "rizetune" } }) }
    const ID: &str = "123456789012345678";

    #[test]
    fn handshake_then_set_activity() {
        let base = uniq();
        let rx = fake_discord(&base, 1, None);
        let p = Presence::with(endpoint(&base), fast());
        p.set(Some(song("Unravel")));
        p.configure(true, ID);
        let Ev::Hello(h) = next(&rx, 5) else { panic!() };
        assert_eq!(h, json!({ "v": 1, "client_id": ID }));
        let Ev::Activity(m, _) = next(&rx, 5) else { panic!() };
        assert_eq!(m["cmd"], "SET_ACTIVITY");
        assert_eq!(m["args"]["pid"], std::process::id());
        assert_eq!(m["args"]["activity"]["details"], "Unravel");
        assert_eq!(m["args"]["activity"]["type"], 2);
        assert_eq!(m["nonce"].as_str().unwrap().len(), 36);
        assert_eq!(p.status()["connected"], true);
        // clearing sends a null activity
        p.set(None);
        let Ev::Activity(m, _) = next(&rx, 5) else { panic!() };
        assert!(m["args"]["activity"].is_null());
        // turning it off hangs up (after a last clear, already sent)
        p.configure(false, ID);
        assert!(matches!(next(&rx, 5), Ev::Gone));
    }

    #[test]
    fn throttles_and_coalesces() {
        // Every bound below is checked on the fake server's receive times (see `Ev`), and the gaps are wide enough
        // that a busy machine (the whole suite in parallel) can't push a correct worker past them.
        let t = Timing { min_gap: Duration::from_millis(1000), window: Duration::from_millis(3000), window_max: 3, ..fast() };
        let base = uniq();
        let rx = fake_discord(&base, 1, None);
        let p = Presence::with(endpoint(&base), t.clone());
        p.configure(true, ID);
        p.set(Some(song("Faixa 0")));
        assert!(matches!(next(&rx, 5), Ev::Hello(_)));
        let Ev::Activity(_, r0) = next(&rx, 5) else { panic!() };
        let mut frames = vec![("Faixa 0".to_string(), r0)];
        // a burst of updates of the same song (pause / seek spam): coalesced, and never closer than min_gap
        for i in 0..20 { p.set(Some(json!({ "details": "Faixa 0", "state": format!("seek {i}") }))); }
        let mut burst = vec![];
        loop {
            let Ev::Activity(m, at) = next(&rx, 5) else { panic!() };
            assert_eq!(m["args"]["activity"]["details"], "Faixa 0");
            let st = m["args"]["activity"]["state"].as_str().unwrap().to_string();
            burst.push(at);
            frames.push(("Faixa 0".into(), at));
            if st == "seek 19" { break; }
        }
        assert!(burst.len() <= 2, "20 updates of one song must collapse into the latest: {} frames", burst.len());
        let mut prev = r0;
        for at in &burst { assert!(at.duration_since(prev) >= t.min_gap, "sent before min_gap: {:?}", at.duration_since(prev)); prev = *at; }
        // a song change skips min_gap: it arrives sooner after the last frame than a throttled update could,
        // and is the very next frame (nothing of the burst trickles out ahead of it)
        p.set(Some(song("Faixa 1")));
        let Ev::Activity(m, at) = next(&rx, 5) else { panic!() };
        assert_eq!(m["args"]["activity"]["details"], "Faixa 1");
        assert!(at.duration_since(prev) < t.min_gap, "song change waited for min_gap: {:?}", at.duration_since(prev));
        frames.push(("Faixa 1".into(), at));
        // never more than window_max frames in any window
        let before = frames.len();
        let (tx2, rx2) = mpsc::channel();
        std::thread::spawn(move || {
            for i in 2..12 { p.set(Some(song(&format!("Faixa {i}")))); std::thread::sleep(Duration::from_millis(150)); }
            let _ = tx2.send(p);
        });
        let end = Instant::now() + Duration::from_secs(20);
        while let Ok(Ev::Activity(m, at)) = rx.recv_timeout(end.saturating_duration_since(Instant::now())) {
            let d = m["args"]["activity"]["details"].as_str().unwrap().to_string();
            assert_ne!(d, "Faixa 0", "a coalesced update trickled out late");
            frames.push((d.clone(), at));
            if d == "Faixa 11" { break; }
        }
        assert_eq!(frames.last().map(|x| x.0.as_str()), Some("Faixa 11"), "the latest song must win");
        assert!(frames.len() - before < 10, "every update was sent: {}", frames.len() - before);
        // window_max = 3: any 4 frames in a row span at least one window
        for w in frames.windows(4) { assert!(w[3].1.duration_since(w[0].1) >= t.window, "rate limit broken: {:?}", w[3].1.duration_since(w[0].1)); }
        let p = rx2.recv().unwrap();
        // the worker counts a frame once it has read Discord's reply, a moment after the server saw it
        let end = Instant::now() + Duration::from_secs(5);
        while p.status()["sent"].as_u64().unwrap() < frames.len() as u64 && Instant::now() < end { std::thread::sleep(Duration::from_millis(10)); }
        assert_eq!(p.status()["sent"].as_u64().unwrap(), frames.len() as u64);
    }

    #[test]
    fn frozen_discord_does_not_park_the_worker() {
        let base = uniq();
        let mut accept = listen(&base);
        let (hold_tx, hold_rx) = mpsc::channel::<()>();
        std::thread::spawn(move || {
            let mut p = accept();
            let _ = read_frame(&mut *p); // the handshake, never answered
            let _ = hold_rx.recv_timeout(Duration::from_secs(30));
            drop(p);
        });
        let p = Presence::with(endpoint(&base), Timing { io_timeout: Duration::from_millis(300), ..fast() });
        p.configure(true, ID);
        let end = Instant::now() + Duration::from_secs(5);
        while p.status()["error"] != "not_running" && Instant::now() < end { std::thread::sleep(Duration::from_millis(20)); }
        let s = p.status();
        assert_eq!(s["error"], "not_running", "the worker is still waiting on the frozen pipe");
        assert_eq!(s["connected"], false);
        drop(hold_tx);
    }

    #[test]
    fn discord_not_running_then_started_then_restarted() {
        let base = uniq();
        let p = Presence::with(endpoint(&base), fast());
        p.configure(true, ID);
        p.set(Some(song("Unravel")));
        std::thread::sleep(Duration::from_millis(300));
        let s = p.status();
        assert_eq!(s["connected"], false);
        assert_eq!(s["error"], "not_running");
        // Discord opens: the backoff finds it and the current song shows up. It "restarts" after one frame.
        let rx = fake_discord(&base, 2, Some(1));
        assert!(matches!(next(&rx, 5), Ev::Hello(_)));
        let Ev::Activity(m, _) = next(&rx, 5) else { panic!() };
        assert_eq!(m["args"]["activity"]["details"], "Unravel");
        assert!(matches!(next(&rx, 5), Ev::Gone));
        // the next update notices the dead pipe, reconnects and re-sends the latest state
        p.set(Some(song("Katharsis")));
        assert!(matches!(next(&rx, 5), Ev::Hello(_)));
        let Ev::Activity(m, _) = next(&rx, 5) else { panic!() };
        assert_eq!(m["args"]["activity"]["details"], "Katharsis");
        assert_eq!(p.status()["connected"], true);
    }

    #[test]
    fn rejected_client_id_is_reported() {
        let base = uniq();
        let mut accept = listen(&base);
        std::thread::spawn(move || {
            let mut p = accept();
            let _ = read_frame(&mut *p);
            let _ = write_frame(&mut *p, OP_CLOSE, json!({ "code": 4000, "message": "Invalid Client ID" }).to_string().as_bytes());
            std::thread::sleep(Duration::from_millis(200));
        });
        let p = Presence::with(endpoint(&base), fast());
        p.configure(true, ID);
        let end = Instant::now() + Duration::from_secs(5);
        while p.status()["error"] != "rejected" && Instant::now() < end { std::thread::sleep(Duration::from_millis(20)); }
        let s = p.status();
        assert_eq!(s["error"], "rejected");
        assert_eq!(s["message"], "Invalid Client ID");
        assert_eq!(s["connected"], false);
    }

    #[test]
    fn off_without_client_id() {
        let p = Presence::with(endpoint(&uniq()), fast());
        p.configure(true, "");
        let s = p.status();
        assert_eq!(s["configured"], !DEFAULT_CLIENT_ID.is_empty());
        assert!(valid_id("") && valid_id(ID) && !valid_id("12ab") && !valid_id("1234"));
    }
}
