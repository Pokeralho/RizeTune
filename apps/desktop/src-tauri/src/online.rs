//! RizeTune Local (desktop): the internet half of the mobile app, without a server.
//! YouTube search / playlists / Mix and audio fetch run through yt-dlp, which the app downloads on first use and keeps
//! updated by itself. Downloads go to Music/RizeTune. Only the local edition answers these commands, and every
//! input is validated (fixed arguments, YouTube URLs only), so a web page can never pass its own yt-dlp options.

use serde_json::{json, Value};
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use tauri::{AppHandle, Emitter, Manager};

const LOCAL: bool = option_env!("RM_LOCAL").is_some();

// Windows uses the "onedir" build (yt-dlp_win.zip): it starts in ~1 s instead of ~2 s, since nothing is unpacked per run.
#[cfg(windows)]
const YTDLP_URL: &str = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_win.zip";
#[cfg(all(not(windows), target_arch = "aarch64"))]
const YTDLP_URL: &str = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux_aarch64";
#[cfg(all(not(windows), not(target_arch = "aarch64")))]
const YTDLP_URL: &str = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux";

pub(crate) fn guard() -> Result<(), String> {
    if LOCAL { Ok(()) } else { Err("disponível só no RizeTune Local".into()) }
}
fn bin_dir(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(app.path().app_local_data_dir().map_err(|e| e.to_string())?.join("bin"))
}
fn bin_path(app: &AppHandle) -> Result<PathBuf, String> {
    #[cfg(windows)]
    return Ok(bin_dir(app)?.join("ytdlp").join("yt-dlp.exe"));
    #[cfg(not(windows))]
    return Ok(bin_dir(app)?.join("yt-dlp"));
}
fn cache_dir(app: &AppHandle) -> Result<PathBuf, String> {
    let d = app.path().app_cache_dir().map_err(|e| e.to_string())?.join("stream");
    std::fs::create_dir_all(&d).map_err(|e| e.to_string())?;
    Ok(d)
}
pub fn music_dir(app: &AppHandle) -> Result<PathBuf, String> {
    let base = app.path().audio_dir().or_else(|_| app.path().home_dir().map(|h| h.join("Music"))).map_err(|e| e.to_string())?;
    let d = base.join("RizeTune");
    std::fs::create_dir_all(&d).map_err(|e| e.to_string())?;
    Ok(d)
}

/// One HTTP agent with timeouts for everything the app fetches itself (a stalled server never pins a thread forever).
pub(crate) fn http() -> &'static ureq::Agent {
    static A: std::sync::OnceLock<ureq::Agent> = std::sync::OnceLock::new();
    A.get_or_init(|| ureq::AgentBuilder::new().timeout_connect(std::time::Duration::from_secs(10)).timeout_read(std::time::Duration::from_secs(30)).build())
}

/// The same, but redirects come back as they are: `follow` checks every hop against an allow-list.
fn http_strict() -> &'static ureq::Agent {
    static A: std::sync::OnceLock<ureq::Agent> = std::sync::OnceLock::new();
    A.get_or_init(|| ureq::AgentBuilder::new().timeout_connect(std::time::Duration::from_secs(10)).timeout_read(std::time::Duration::from_secs(30)).redirects(0).build())
}

/// An https URL with no credentials or custom port whose host passes `host_ok`. Parsed, not prefix-matched:
/// "https://is@evil.example#.mzstatic.com/" has host evil.example.
pub(crate) fn https_to(u: &tauri::Url, host_ok: impl Fn(&str) -> bool) -> bool {
    u.scheme() == "https" && u.username().is_empty() && u.password().is_none() && u.port().is_none() && u.host_str().is_some_and(host_ok)
}

pub(crate) enum Hop { Http(Box<ureq::Error>), Refused(tauri::Url), Bad(String) }
const MAX_HOPS: usize = 5;
/// GET `start` following redirects by hand, each target checked with `ok` before it is requested.
pub(crate) fn follow(start: tauri::Url, ok: impl Fn(&tauri::Url) -> bool, send: impl Fn(&str) -> Result<ureq::Response, Box<ureq::Error>>) -> Result<(ureq::Response, tauri::Url), Hop> {
    let mut cur = start;
    for _ in 0..=MAX_HOPS {
        let r = send(cur.as_str()).map_err(Hop::Http)?;
        if !(300..400).contains(&r.status()) { return Ok((r, cur)); }
        let loc = r.header("Location").ok_or_else(|| Hop::Bad(format!("HTTP {} sem destino", r.status())))?;
        let mut next = cur.join(loc).map_err(|e| Hop::Bad(e.to_string()))?;
        next.set_fragment(None);
        if !ok(&next) { return Err(Hop::Refused(next)); }
        cur = next;
    }
    Err(Hop::Bad("redirecionamentos demais".into()))
}

/// Arguments every yt-dlp run gets: never read the user's own yt-dlp config, and give up on dead connections.
const BASE: [&str; 5] = ["--ignore-config", "--no-warnings", "--socket-timeout", "10", "--no-playlist"];

// ---------------------------------------------------------------- YouTube's bot check
// yt-dlp answers YouTube's JavaScript challenges with a JS engine (its solver scripts ship inside the official build).
// Without one it drops its best client and YouTube asks "Sign in to confirm you're not a bot" far more often.
// Priority (yt-dlp's own): Deno if installed > Node 22+ if installed > the small QuickJS-NG the app keeps in bin/qjs.
#[cfg(windows)]
const QJS_ASSET: &str = "qjs-windows-x86_64.exe";
#[cfg(all(target_os = "linux", target_arch = "aarch64"))]
const QJS_ASSET: &str = "qjs-linux-aarch64";
#[cfg(all(target_os = "linux", not(target_arch = "aarch64")))]
const QJS_ASSET: &str = "qjs-linux-x86_64";
#[cfg(all(target_os = "macos", target_arch = "aarch64"))]
const QJS_ASSET: &str = "qjs-darwin-arm64";
#[cfg(all(target_os = "macos", not(target_arch = "aarch64")))]
const QJS_ASSET: &str = "qjs-darwin-x86_64";
fn qjs_path(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(bin_dir(app)?.join("qjs").join(if cfg!(windows) { "qjs.exe" } else { "qjs" })) // yt-dlp wants it named qjs
}
/// Download QuickJS-NG (~2 MB, official release) into bin/qjs. Never installs an error page as the program.
fn install_qjs(app: &AppHandle) -> Result<(), String> { download_qjs(&qjs_path(app)?) }
fn download_qjs(path: &Path) -> Result<(), String> {
    let dir = path.parent().ok_or("pasta inválida")?.to_path_buf();
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let url = format!("https://github.com/quickjs-ng/quickjs/releases/latest/download/{QJS_ASSET}");
    let resp = http().get(&url).call().map_err(|e| e.to_string())?;
    let mut buf = vec![];
    std::io::Read::read_to_end(&mut resp.into_reader(), &mut buf).map_err(|e| e.to_string())?;
    let magic_ok = buf.starts_with(b"MZ") || buf.starts_with(b"\x7fELF") || buf.starts_with(&[0xcf, 0xfa, 0xed, 0xfe]) || buf.starts_with(&[0xca, 0xfe, 0xba, 0xbe]);
    if buf.len() < 500_000 || !magic_ok { return Err("download do QuickJS inválido".into()); }
    let tmp = dir.join("qjs.part");
    std::fs::write(&tmp, &buf).map_err(|e| e.to_string())?;
    #[cfg(not(windows))]
    { use std::os::unix::fs::PermissionsExt; let _ = std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o755)); }
    let _ = std::fs::remove_file(path);
    std::fs::rename(&tmp, path).map_err(|e| e.to_string())?;
    let _ = std::fs::write(dir.join("qjs.checked"), now().to_string());
    Ok(())
}
static QJS_FETCH: std::sync::Mutex<()> = std::sync::Mutex::new(());
/// Install QuickJS if missing (or 30+ days old). Quiet: without it yt-dlp still runs, just with fewer clients.
fn ensure_qjs(app: &AppHandle) {
    let Ok(path) = qjs_path(app) else { return };
    let _one = QJS_FETCH.lock().unwrap_or_else(|e| e.into_inner());
    let checked = path.parent().map(|d| d.join("qjs.checked")).and_then(|f| std::fs::read_to_string(f).ok()).and_then(|s| s.trim().parse::<u64>().ok()).unwrap_or(0);
    if !path.exists() || now().saturating_sub(checked) > 30 * 86_400 { let _ = install_qjs(app); }
}
/// `<prog> --version` of a program on the PATH ("v26.1.0", "deno 2.9.9 (...)"), None when missing.
fn version_of(prog: &str) -> Option<String> {
    let mut c = Command::new(prog);
    #[cfg(windows)]
    { use std::os::windows::process::CommandExt; c.creation_flags(0x0800_0000); }
    let o = c.arg("--version").stdin(Stdio::null()).output().ok().filter(|o| o.status.success())?;
    String::from_utf8_lossy(&o.stdout).lines().next().map(|l| l.trim().to_string()).filter(|l| !l.is_empty())
}
fn node_version() -> Option<String> {
    static NODE: std::sync::OnceLock<Option<String>> = std::sync::OnceLock::new();
    NODE.get_or_init(|| version_of("node")).clone()
}
fn deno_version() -> Option<String> {
    static DENO: std::sync::OnceLock<Option<String>> = std::sync::OnceLock::new();
    DENO.get_or_init(|| version_of("deno")).clone()
}
/// Node.js 22+ on the PATH (yt-dlp's minimum for its challenge solver).
fn node_ok() -> bool {
    node_version().and_then(|v| v.trim_start_matches('v').split('.').next().and_then(|m| m.parse::<u32>().ok())).is_some_and(|major| major >= 22)
}
/// The --js-runtimes arguments for this machine (Deno stays enabled by yt-dlp's own default).
fn js_args(app: &AppHandle) -> Vec<String> {
    let mut a = vec![];
    if node_ok() { a.extend(["--js-runtimes".to_string(), "node".to_string()]); }
    if let Ok(q) = qjs_path(app) { if q.exists() { a.extend(["--js-runtimes".to_string(), format!("quickjs:{}", q.to_string_lossy())]); } }
    a
}
/// "Sign in to confirm you're not a bot" and friends: YouTube is challenging this network, not refusing the video.
pub(crate) fn bot_blocked(err: &str) -> bool {
    let e = err.to_ascii_lowercase();
    // "Sign in to confirm your age" is about the video: another network would hear the same
    e.contains("not a bot") || (e.contains("sign in to confirm") && !e.contains("confirm your age")) || (e.contains("confirm you") && e.contains("bot"))
}
/// Each try of an extraction: yt-dlp's defaults first, then YouTube clients that are challenged less often.
const CLIENT_TRIES: [Option<&str>; 3] = [None, Some("youtube:player_client=android_vr"), Some("youtube:player_client=tv_simply,web_embedded,mweb")]; // android_vr: what YoutubeExplode-based apps use; needs no PO token
/// One try of an extraction: which YouTube clients, and whether it goes with the user's YouTube session.
#[derive(Clone, Copy, PartialEq, Debug)]
pub(crate) struct Try { pub clients: Option<&'static str>, pub login: bool }
/// The tries of one extraction still to run, and what the failed ones said. Anonymous access and the user's session stand
/// in for each other: while one of them gets through, the song plays. After a block every remaining try still runs,
/// whatever the next client answers ("Requested format is not available" from a client with no audio for that video), and
/// the block is what gets reported: it is the real reason, and the one the user can act on (sign in, turn the VPN off).
pub(crate) struct Tries { left: std::collections::VecDeque<Try>, block: Option<String>, last: String, again: bool, refused: bool, probe: bool }
impl Tries {
    pub(crate) fn new(order: Vec<Try>) -> Tries { Tries { left: order.into(), block: None, last: String::new(), again: false, refused: false, probe: false } }
    pub(crate) fn next(&mut self) -> Option<Try> { self.left.pop_front() }
    /// The session ended during its try: once more with a renewed one.
    pub(crate) fn renew(&mut self, t: Try, ended: bool) { if t.login && ended && !self.again { self.again = true; self.left.push_front(t); } }
    /// Note a failure → is there another try worth running?
    pub(crate) fn add(&mut self, t: Try, err: String) -> bool {
        if self.probe && !t.login && bot_blocked(&err) { self.left.retain(|n| n.login); } // still refused: one question was enough
        if bot_blocked(&err) { self.refused |= !t.login; self.block.get_or_insert_with(|| err.clone()); }
        // the default clients refused the video itself: other clients would say the same, only the account may see more
        if self.block.is_none() && !t.login && t.clients.is_none() { self.left.retain(|n| n.login && !gone(&err)); }
        self.last = err;
        !self.left.is_empty()
    }
    pub(crate) fn error(self) -> String {
        if let Some(b) = self.block.as_ref().filter(|b| *b != RESTING) { remember(b); } // Diagnóstico shows it too, not the last client's side effect
        self.block.unwrap_or(self.last)
    }
}
/// A video that is gone for everybody, signed in or not.
fn gone(err: &str) -> bool { ["has been removed", "been terminated", "does not exist"].iter().any(|x| err.contains(x)) }

/// What this network last accepted, kept between starts so that no song waits for a refusal already known: the anonymous
/// clients that worked (`client`, seen `at`) and when YouTube `refused` them all but took the user's session.
#[derive(Clone, Copy, Default, PartialEq, Debug, serde::Serialize, serde::Deserialize)]
pub(crate) struct Access {
    client: usize, at: u64, refused: u64,
    /// Anonymous access rests until then, after `blocks` refusals in a row on the network `net`.
    #[serde(default)] rest: u64, #[serde(default)] blocks: u32, #[serde(default)] net: Option<std::net::IpAddr>,
}
const ACCESS_KEEP: u64 = 6 * 3600; // then the usual way is tried again: blocks come and go
/// A network that YouTube refuses is left alone for a while, longer each time: insisting only makes the refusal last.
const REST_MIN: u64 = 15 * 60;
const REST_MAX: u64 = 2 * 3600;
/// What a song gets while resting. It reads as the refusal it stands for, and nothing was asked to YouTube.
const RESTING: &str = "Sign in to confirm you're not a bot (em descanso)";
impl Access {
    /// The access after `t` worked; `blocked` = an anonymous try was refused on the way.
    pub(crate) fn learn(self, t: Try, blocked: bool, now: u64) -> Access {
        if t.login { return if blocked { Access { refused: now, ..self } } else { self }; }
        let client = CLIENT_TRIES.iter().position(|c| *c == t.clients).unwrap_or(0);
        // the same way keeps its age, so that the default one gets another chance
        Access { client, at: if client == self.client && now < self.at + ACCESS_KEEP { self.at } else { now }, ..Access::default() }
    }
    /// Every anonymous try of a song was refused: rest. Songs that were already on their way when the rest began don't make it longer.
    fn refuse(self, now: u64, net: Option<std::net::IpAddr>) -> Access {
        if self.resting(now, net) > 0 { return self; }
        let blocks = if self.fresh(now, net) { 1 } else { self.blocks + 1 };
        Access { rest: now + (REST_MIN << (blocks - 1).min(8)).min(REST_MAX), blocks, net, ..self }
    }
    /// Seconds left of the rest. Another network (a VPN turned off, another Wi-Fi) has nothing to do with it.
    fn resting(self, now: u64, net: Option<std::net::IpAddr>) -> u64 { let left = self.rest.saturating_sub(now); if self.net == net && left <= REST_MAX { left } else { 0 } } // more: the clock was set back
    /// No refusal that still counts.
    fn fresh(self, now: u64, net: Option<std::net::IpAddr>) -> bool { self.blocks == 0 || self.net != net || now > self.rest + ACCESS_KEEP }
    /// The tries a song gets now: no anonymous one during a rest. After it a first one, each time with other clients, tells whether the refusal goes on: the
    /// others follow only if it says something else.
    fn allow(self, mut v: Vec<Try>, now: u64, net: Option<std::net::IpAddr>) -> Tries {
        let resting = self.resting(now, net) > 0;
        if resting { v.retain(|t| t.login); }
        let probe = !resting && !self.fresh(now, net);
        if probe {
            let anon: Vec<usize> = (0..v.len()).filter(|i| !v[*i].login).collect();
            v.swap(anon[0], anon[self.blocks as usize % anon.len()]);
        }
        Tries { block: resting.then(|| RESTING.to_string()), probe, ..Tries::new(v) }
    }
}
static ACCESS: std::sync::Mutex<Option<Access>> = std::sync::Mutex::new(None);
fn access_file(app: &AppHandle) -> Option<PathBuf> { Some(app.path().app_cache_dir().ok()?.join("access.json")) }
fn access(app: &AppHandle) -> Access {
    *ACCESS.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_with(|| access_file(app)
        .and_then(|f| std::fs::read(f).ok()).and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default())
}
/// `t` got through: remember it for the next songs.
fn learn(app: &AppHandle, t: Try, blocked: bool) { let a = access(app); keep_access(app, a, a.learn(t, blocked, now())); }
fn keep_access(app: &AppHandle, old: Access, new: Access) {
    if new == old { return; }
    *ACCESS.lock().unwrap_or_else(|e| e.into_inner()) = Some(new);
    if let (Some(f), Ok(b)) = (access_file(app), serde_json::to_vec(&new)) { let _ = std::fs::write(f, b); }
}

/// This PC's own address on the way out, which changes with the network (nothing is sent: connecting a UDP socket only picks a route).
fn network() -> Option<std::net::IpAddr> {
    let s = std::net::UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect("8.8.8.8:53").ok()?;
    Some(s.local_addr().ok()?.ip())
}
/// The tries of one song.
fn attempt(app: &AppHandle) -> Tries { access(app).allow(tries(app), now(), network()) }
/// No try worked → what to say. If YouTube refused the network, anonymous access starts to rest.
fn give_up(app: &AppHandle, fails: Tries) -> String {
    if fails.refused { refuse(app); }
    fails.error()
}
fn refuse(app: &AppHandle) { let a = access(app); keep_access(app, a, a.refuse(now(), network())); }
/// Seconds until anonymous access is tried again (0 = it is not resting).
pub(crate) fn resting(app: &AppHandle) -> u64 { access(app).resting(now(), network()) }

/// The order of tries: anonymous access first, starting with the clients that last worked here, and the user's session as
/// the reserve. The session goes first only on a network that refused all of them a short while ago: YouTube ends a session
/// that is used for everything within hours, and the songs must not depend on it.
pub(crate) fn order(logged_in: bool, a: Access, now: u64) -> Vec<Try> {
    let mut v: Vec<Try> = CLIENT_TRIES.iter().map(|c| Try { clients: *c, login: false }).collect();
    if a.client < v.len() && now < a.at + ACCESS_KEEP { let best = v.remove(a.client); v.insert(0, best); }
    if logged_in { v.insert(if now < a.refused + ACCESS_KEEP { 0 } else { v.len() }, Try { clients: None, login: true }); }
    v
}
fn tries(app: &AppHandle) -> Vec<Try> { order(crate::ytlogin::usable(app), access(app), now()) }
/// The session copy for a signed-in try (None for anonymous ones).
fn session_for(app: &AppHandle, t: Try) -> Option<crate::ytlogin::Session> { if t.login { crate::ytlogin::session_now(app) } else { None } }
/// Everything a run needs besides its own arguments: base flags, JS engine, other YouTube clients, the session.
fn yt_args(app: &AppHandle, base: &[&str], t: Try, sess: Option<&crate::ytlogin::Session>) -> Vec<String> {
    let mut a: Vec<String> = base.iter().map(|x| x.to_string()).collect();
    a.extend(js_args(app));
    if let Some(c) = t.clients { a.extend(["--extractor-args".to_string(), c.to_string()]); }
    if let Some(s) = sess { a.extend(["--cookies".to_string(), s.path()]); }
    a
}

/// One run of a try. A signed-in one keeps yt-dlp's warnings, because that is where it says that YouTube ended the session;
/// it saves the refreshed cookies when the run worked and the session is still good.
fn run_try(bin: &Path, args: &[String], sess: Option<&crate::ytlogin::Session>, secs: u64) -> Result<std::process::Output, String> {
    let out = run(bin, &for_try(args, sess.is_some()), secs)?;
    if let Some(s) = sess { note_session(s, &out.stderr, out.status.success()); }
    Ok(out)
}
fn for_try(args: &[String], login: bool) -> Vec<&str> { args.iter().map(String::as_str).filter(|a| !login || *a != "--no-warnings").collect() }
fn note_session(s: &crate::ytlogin::Session, stderr: &[u8], ok: bool) {
    if crate::ytlogin::session_ended(stderr) { s.ended() } else if ok { s.save() }
}

/// Run yt-dlp and collect its output, killing it after `secs` (a hung extraction must not leave ▶ spinning forever).
fn run(bin: &Path, args: &[&str], secs: u64) -> Result<std::process::Output, String> {
    let mut child = cmd(bin).args(args).stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()).spawn().map_err(|e| e.to_string())?;
    let (mut so, mut se) = (child.stdout.take().unwrap(), child.stderr.take().unwrap());
    let child = Kid::new(child);
    let a = std::thread::spawn(move || { let mut v = vec![]; let _ = std::io::Read::read_to_end(&mut so, &mut v); v });
    let b = std::thread::spawn(move || { let mut v = vec![]; let _ = std::io::Read::read_to_end(&mut se, &mut v); v });
    let end = std::time::Instant::now() + std::time::Duration::from_secs(secs);
    let status = loop {
        if let Some(st) = child.get().try_wait().map_err(|e| e.to_string())? { break st; }
        if std::time::Instant::now() > end { child.kill(); return Err("o servidor de áudio demorou para responder (timeout)".into()); }
        std::thread::sleep(std::time::Duration::from_millis(40));
    };
    Ok(std::process::Output { status, stdout: a.join().unwrap_or_default(), stderr: b.join().unwrap_or_default() })
}
fn last_error(stderr: &[u8], fallback: &str) -> String {
    let e: String = String::from_utf8_lossy(stderr).lines().filter(|l| l.contains("ERROR")).last().unwrap_or(fallback).replace("ERROR: ", "").chars().take(200).collect();
    remember(&e);
    e
}
/// The last thing yt-dlp complained about (with when), shown in Ajustes → Diagnóstico do YouTube.
static LAST_ERR: std::sync::Mutex<Option<(u64, String)>> = std::sync::Mutex::new(None);
fn remember(err: &str) {
    *LAST_ERR.lock().unwrap_or_else(|e| e.into_inner()) = Some((now(), err.to_string()));
}

fn cmd(bin: &Path) -> Command {
    let mut c = Command::new(bin);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        c.creation_flags(0x0800_0000); // CREATE_NO_WINDOW: no console flashing
    }
    // Windows consoles default to the ANSI code page: without this, yt-dlp prints "Coração.opus" as mojibake and the
    // path it reports no longer exists (--encoding utf-8 asks the same of yt-dlp itself)
    c.env("PYTHONUTF8", "1").env("PYTHONIOENCODING", "utf-8");
    c
}

/// yt-dlp processes still running: the app kills them on exit (a download must not outlive the player).
static KIDS: std::sync::Mutex<Vec<(u64, std::sync::Arc<std::sync::Mutex<std::process::Child>>)>> = std::sync::Mutex::new(Vec::new());
/// A child in `KIDS`, removed from it when this drops.
struct Kid { id: u64, child: std::sync::Arc<std::sync::Mutex<std::process::Child>> }
impl Kid {
    fn new(c: std::process::Child) -> Kid {
        static N: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
        let id = N.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let child = std::sync::Arc::new(std::sync::Mutex::new(c));
        KIDS.lock().unwrap_or_else(|e| e.into_inner()).push((id, child.clone()));
        Kid { id, child }
    }
    fn get(&self) -> std::sync::MutexGuard<'_, std::process::Child> { self.child.lock().unwrap_or_else(|e| e.into_inner()) }
    fn kill(&self) { let mut c = self.get(); let _ = c.kill(); let _ = c.wait(); }
}
impl Drop for Kid {
    fn drop(&mut self) { KIDS.lock().unwrap_or_else(|e| e.into_inner()).retain(|k| k.0 != self.id); }
}
/// App exit: stop every yt-dlp still running. A child whose lock is taken is being waited on or killed already
/// (it closed its output): exit never blocks on it.
pub fn kill_children() {
    let kids: Vec<_> = KIDS.lock().unwrap_or_else(|e| e.into_inner()).iter().map(|k| k.1.clone()).collect();
    for k in kids {
        let c = match k.try_lock() { Ok(c) => Some(c), Err(std::sync::TryLockError::Poisoned(e)) => Some(e.into_inner()), Err(_) => None };
        if let Some(mut c) = c { let _ = c.kill(); }
    }
}

/// Latest yt-dlp release tag (GitHub redirects /releases/latest → /releases/tag/<version>).
fn latest_tag() -> Option<String> {
    let r = http().get("https://github.com/yt-dlp/yt-dlp/releases/latest").call().ok()?;
    r.get_url().rsplit('/').next().map(String::from).filter(|t| !t.is_empty() && t != "latest")
}

/// Download + install the official yt-dlp build into bin/ (atomic swap; the old copy keeps working until then).
fn install(app: &AppHandle) -> Result<(), String> {
    let dir = bin_dir(app)?;
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let resp = http().get(YTDLP_URL).call().map_err(|e| format!("não consegui baixar o motor de áudio: {e}"))?;
    let mut buf = vec![];
    std::io::Read::read_to_end(&mut resp.into_reader(), &mut buf).map_err(|e| e.to_string())?;
    // never install an error page or a truncated download as the program
    if buf.len() < 1_000_000 { return Err("download do motor de áudio incompleto — tente de novo".into()); }
    #[cfg(not(windows))]
    if !buf.starts_with(b"ELF") { return Err("download do motor de áudio inválido".into()); }
    #[cfg(windows)]
    {
        let fresh = dir.join("ytdlp.new");
        let _ = std::fs::remove_dir_all(&fresh);
        zip::ZipArchive::new(std::io::Cursor::new(buf)).map_err(|e| e.to_string())?.extract(&fresh).map_err(|e| e.to_string())?;
        if !fresh.join("yt-dlp.exe").exists() { return Err("pacote do yt-dlp inesperado".into()); }
        let live = dir.join("ytdlp");
        let old = dir.join("ytdlp.old");
        let _ = std::fs::remove_dir_all(&old);
        if live.exists() { std::fs::rename(&live, &old).map_err(|e| e.to_string())?; }
        std::fs::rename(&fresh, &live).map_err(|e| e.to_string())?;
        let _ = std::fs::remove_dir_all(&old);
    }
    #[cfg(not(windows))]
    {
        use std::os::unix::fs::PermissionsExt;
        let bin = bin_path(app)?;
        let tmp = bin.with_extension("part");
        std::fs::write(&tmp, &buf).map_err(|e| e.to_string())?;
        let _ = std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o755));
        std::fs::rename(&tmp, &bin).map_err(|e| e.to_string())?;
    }
    if let Some(tag) = latest_tag() { let _ = std::fs::write(dir.join("ytdlp.version"), tag); }
    let _ = std::fs::write(dir.join("ytdlp.checked"), now().to_string()); // only after a good install: a failed one retries next launch
    Ok(())
}

/// yt-dlp is fetched on first use (official release).
static FETCH: std::sync::Mutex<()> = std::sync::Mutex::new(());
fn ensure(app: &AppHandle) -> Result<PathBuf, String> {
    let bin = bin_path(app)?;
    if bin.exists() { return Ok(bin); }
    let _one = FETCH.lock().unwrap_or_else(|e| e.into_inner()); // two searches at once: download it only once
    if !bin.exists() { install(app)?; }
    Ok(bin)
}
fn now() -> u64 { std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0) }

/// Background, at startup: install yt-dlp ahead of the first search, and keep it current (checked at most once a day —
/// YouTube changes often and an old yt-dlp is the #1 cause of "não toca").
pub fn auto_update(app: AppHandle) {
    if !LOCAL { return; }
    std::thread::spawn(move || {
        crate::ytlogin::sweep(&app);
        let Ok(dir) = bin_dir(&app) else { return };
        // the first run of the day reads the whole engine from disk: do it now, not on the first ▶
        std::thread::spawn({ let app = app.clone(); move || {
            let _ = (node_version(), deno_version());
            if let Some(b) = bin_path(&app).ok().filter(|b| b.exists()) { let _ = run(&b, &["--ignore-config", "--version"], 30); }
        } });
        ensure_qjs(&app); // the JS engine yt-dlp uses for YouTube's challenges (small, once a month)
        let _one = FETCH.lock().unwrap_or_else(|e| e.into_inner());
        if !bin_path(&app).is_ok_and(|b| b.exists()) { let _ = install(&app); return; }
        let last = std::fs::read_to_string(dir.join("ytdlp.checked")).ok().and_then(|s| s.trim().parse::<u64>().ok()).unwrap_or(0);
        if now().saturating_sub(last) < 86_400 { return; }
        let have = std::fs::read_to_string(dir.join("ytdlp.version")).unwrap_or_default();
        match latest_tag() {
            Some(tag) if tag.trim() != have.trim() => { let _ = install(&app); }
            Some(_) => { let _ = std::fs::write(dir.join("ytdlp.checked"), now().to_string()); } // up to date
            None => {} // offline: check again next launch
        }
    });
}

fn run_json(app: &AppHandle, args: &[&str]) -> Result<Value, String> {
    let bin = ensure(app)?;
    let mut fails = Tries::new(tries(app));
    while let Some(t) = fails.next() {
        let sess = session_for(app, t);
        if t.login && sess.is_none() { continue; }
        let mut all = yt_args(app, &["--ignore-config", "--socket-timeout", "10"], t, sess.as_ref());
        all.extend(args.iter().map(|x| x.to_string()));
        let err = match run_try(&bin, &all, sess.as_ref(), 45) {
            // a list that opens anonymously says nothing about songs: it must not end their rest
            Ok(out) if out.status.success() => { if t.login { learn(app, t, fails.refused); } return serde_json::from_slice(&out.stdout).map_err(|e| e.to_string()); }
            Ok(out) => last_error(&out.stderr, "falhou"),
            Err(e) => e,
        };
        fails.renew(t, crate::ytlogin::copy_ended(app));
        if !fails.add(t, err) { break; }
        ensure_qjs(app);
    }
    Err(fails.error())
}

fn yt_url_ok(u: &str) -> bool {
    let u = u.trim();
    (u.starts_with("https://www.youtube.com/") || u.starts_with("https://music.youtube.com/") || u.starts_with("https://m.youtube.com/")
        || u.starts_with("https://youtube.com/") || u.starts_with("https://youtu.be/"))
        && !u.contains(char::is_whitespace)
}

/// The 11-character id of a single YouTube video → its canonical watch URL (None for channels, playlists, anything else).
pub(crate) fn video_url(u: &str) -> Option<String> {
    if !yt_url_ok(u) { return None; }
    let rest = u.trim().split_once("://")?.1;
    let (host, path) = rest.split_once('/').unwrap_or((rest, ""));
    let id = if host.ends_with("youtu.be") { path.split(['?', '&', '#', '/']).next() }
        else if let Some(q) = path.strip_prefix("watch?").or_else(|| path.split_once("watch?").map(|x| x.1)) { q.split('&').find_map(|kv| kv.strip_prefix("v=")) }
        else { path.strip_prefix("shorts/").or_else(|| path.strip_prefix("embed/")).or_else(|| path.strip_prefix("live/")).and_then(|x| x.split(['?', '&', '#', '/']).next()) }?;
    (id.len() == 11 && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')).then(|| format!("https://www.youtube.com/watch?v={id}"))
}

fn thumb(e: &Value) -> Value {
    e["thumbnails"].as_array().and_then(|a| a.iter().filter(|t| t["url"].is_string()).max_by_key(|t| t["width"].as_u64().unwrap_or(0)))
        .map(|t| t["url"].clone()).unwrap_or(Value::Null)
}
fn item(e: &Value) -> Value {
    let id = e["id"].as_str().unwrap_or_default();
    let url = e["url"].as_str().filter(|u| u.starts_with("http")).map(String::from).unwrap_or_else(|| format!("https://www.youtube.com/watch?v={id}"));
    json!({
        "id": id, "url": url, "title": e["title"], "channel": e["channel"].as_str().or(e["uploader"].as_str()).unwrap_or(""),
        "durationMs": e["duration"].as_f64().map(|d| (d * 1000.0) as u64), "thumb": thumb(e),
        "count": e["playlist_count"],
    })
}

fn urlenc(s: &str) -> String {
    s.bytes().map(|b| match b {
        b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => (b as char).to_string(),
        b' ' => "+".into(),
        _ => format!("%{b:02X}"),
    }).collect()
}

/// Fast path for video search: YouTube's own search API (≈0.4 s) instead of starting yt-dlp (≈2.8 s).
fn quick_search(q: &str) -> Result<Vec<Value>, String> {
    let body = json!({ "context": { "client": { "clientName": "WEB", "clientVersion": "2.20251120.01.00", "hl": "pt", "gl": "BR" } }, "query": q, "params": "EgIQAQ==" });
    let r: Value = http().post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
        .set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Safari/537.36")
        .timeout(std::time::Duration::from_secs(6))
        .send_json(body).map_err(|e| e.to_string())?.into_json().map_err(|e| e.to_string())?;
    fn walk(v: &Value, out: &mut Vec<Value>) {
        match v {
            Value::Object(m) => { if let Some(vr) = m.get("videoRenderer") { out.push(vr.clone()); } for x in m.values() { walk(x, out); } }
            Value::Array(a) => for x in a { walk(x, out) },
            _ => {}
        }
    }
    let mut vrs = vec![];
    walk(&r, &mut vrs);
    let secs = |t: &str| t.split(':').try_fold(0u64, |acc, p| p.trim().parse::<u64>().ok().map(|n| acc * 60 + n));
    let list: Vec<Value> = vrs.iter().filter_map(|v| {
        let id = v["videoId"].as_str()?;
        let dur = v["lengthText"]["simpleText"].as_str().and_then(secs)?; // no length = live / upcoming
        let title = v["title"]["runs"][0]["text"].as_str().or(v["title"]["simpleText"].as_str())?;
        let channel = v["ownerText"]["runs"][0]["text"].as_str().or(v["longBylineText"]["runs"][0]["text"].as_str()).unwrap_or("");
        let thumb = v["thumbnail"]["thumbnails"].as_array().and_then(|a| a.last()).and_then(|t| t["url"].as_str()).unwrap_or("");
        Some(json!({ "id": id, "url": format!("https://www.youtube.com/watch?v={id}"), "title": title, "channel": channel, "durationMs": dur * 1000, "thumb": thumb, "count": null }))
    }).take(15).collect();
    if list.is_empty() { Err("sem resultados".into()) } else { Ok(list) }
}

/// kind = "videos" | "playlists"
#[tauri::command]
pub async fn yt_search(app: AppHandle, query: String, kind: String) -> Result<Value, String> {
    guard()?;
    let q: String = query.chars().filter(|c| !c.is_control()).take(200).collect();
    if q.trim().is_empty() { return Ok(json!([])); }
    tauri::async_runtime::spawn_blocking(move || {
        if kind != "playlists" { if let Ok(list) = quick_search(&q) { return Ok(json!(list)); } } // falls back to yt-dlp
        let target = if kind == "playlists" {
            format!("https://www.youtube.com/results?search_query={}&sp=EgIQAw%3D%3D", urlenc(&q))
        } else {
            format!("ytsearch15:{q}")
        };
        let j = run_json(&app, &["--flat-playlist", "-J", "--no-warnings", "--playlist-end", "15", "--", &target])?;
        let list: Vec<Value> = j["entries"].as_array().cloned().unwrap_or_default().iter()
            .filter(|e| if kind == "playlists" { e["url"].as_str().is_some_and(|u| u.contains("list=")) } else { e["duration"].is_number() })
            .map(item).collect();
        Ok(json!(list))
    }).await.map_err(|e| e.to_string())?
}

/// Songs of a YouTube playlist / Mix (long videos skipped).
#[tauri::command]
pub async fn yt_list(app: AppHandle, url: String, max: Option<u32>) -> Result<Value, String> {
    guard()?;
    if !yt_url_ok(&url) { return Err("link de vídeo inválido".into()); }
    let max = max.unwrap_or(200).clamp(1, 500).to_string();
    tauri::async_runtime::spawn_blocking(move || {
        let j = run_json(&app, &["--flat-playlist", "-J", "--no-warnings", "--yes-playlist", "--playlist-end", &max, "--", &url])?;
        let list: Vec<Value> = j["entries"].as_array().cloned().unwrap_or_default().iter()
            .filter(|e| e["duration"].as_f64().map_or(true, |d| d > 0.0 && d < 1200.0) && e["title"].as_str().is_some_and(|t| t != "[Private video]" && t != "[Deleted video]"))
            .map(item).collect();
        Ok(json!({ "title": j["title"], "items": list }))
    }).await.map_err(|e| e.to_string())?
}

/// The signed-in user's recent history and liked songs (YouTube / YouTube Music), for the recommendations in Início. Runs only
/// with their session; the page keeps the result on this PC. One list failing (or empty) leaves the other.
#[tauri::command]
pub async fn yt_taste(app: AppHandle) -> Result<Value, String> {
    guard()?;
    tauri::async_runtime::spawn_blocking(move || {
        let bin = ensure(&app)?;
        let read = |url: &str| -> Result<Value, String> {
            let t = Try { clients: None, login: true };
            let s = session_for(&app, t).ok_or("entre com sua conta do Google primeiro")?;
            let mut a = yt_args(&app, &["--ignore-config", "--socket-timeout", "10"], t, Some(&s));
            a.extend(["--flat-playlist", "-J", "--no-warnings", "--playlist-end", "200", "--", url].map(String::from));
            let out = run_try(&bin, &a, Some(&s), 60)?;
            if !out.status.success() || crate::ytlogin::session_ended(&out.stderr) { return Err(last_error(&out.stderr, "o servidor de áudio encerrou a sessão")); }
            let j: Value = serde_json::from_slice(&out.stdout).map_err(|e| e.to_string())?;
            Ok(j["entries"].as_array().map(|l| l.iter().filter(|e| e["id"].as_str().is_some_and(|i| i.len() == 11) && e["title"].is_string()).map(item).collect()).unwrap_or(json!([])))
        };
        // both at once: each takes seconds
        let (history, liked) = std::thread::scope(|sc| {
            let h = sc.spawn(|| read("https://www.youtube.com/feed/history"));
            let l = read("https://music.youtube.com/playlist?list=LM");
            (h.join().unwrap_or_else(|_| Err("a leitura do histórico falhou".into())), l)
        });
        if let (Err(e), Err(_)) = (&history, &liked) { return Err(e.clone()); }
        Ok(json!({ "history": history.unwrap_or(json!([])), "liked": liked.unwrap_or(json!([])) }))
    }).await.map_err(|e| e.to_string())?
}

/// Instant play: resolve the audio's direct link (cached per video for 4 h) and serve it through the local streaming
/// proxy, so playback starts after the first piece instead of after the whole download.
static RESOLVED: std::sync::OnceLock<std::sync::Mutex<Links>> = std::sync::OnceLock::new();
// Windows (WebView2 = Chromium) plays WebM/Opus: YouTube's best audio (~130-160 kb/s Opus). Elsewhere AAC is the safe one.
#[cfg(windows)]
const STREAM_FMT: &str = "bestaudio[acodec=opus]/bestaudio[ext=m4a]/bestaudio";
#[cfg(not(windows))]
const STREAM_FMT: &str = "bestaudio[ext=m4a]/bestaudio";
/// Streaming needs a plain https link: skip the HLS / DASH manifests (a round trip each, and the proxy can't play them).
/// yt-dlp keeps only the last --extractor-args per site, so this joins the one that picks the clients.
fn stream_args(mut a: Vec<String>) -> Vec<String> {
    match a.iter_mut().find(|x| x.starts_with("youtube:")) {
        Some(x) => x.push_str(";skip=hls,dash"),
        None => a.extend(["--extractor-args".to_string(), "youtube:skip=hls,dash".to_string()]),
    }
    a
}
/// Resolved links survive a restart, so a song played earlier today starts at once. They are tied to this network: when
/// one is refused the player asks again with fresh = true.
fn links_file(app: &AppHandle) -> Option<PathBuf> { Some(app.path().app_cache_dir().ok()?.join("links.json")) }
type Links = std::collections::HashMap<String, (String, String, u64)>;
fn read_links(f: &Path, now: u64) -> Links {
    let mut l: Links = std::fs::read(f).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    // what comes back from disk is only ever a googlevideo link that is still valid
    l.retain(|_, e| e.2 > now && tauri::Url::parse(&e.0).is_ok_and(|u| https_to(&u, |h| h.ends_with(".googlevideo.com"))));
    l
}
fn write_links(f: &Path, l: &Links, now: u64) {
    let keep: Links = l.iter().filter(|(_, e)| e.2 > now).map(|(k, e)| (k.clone(), e.clone())).collect();
    if let Some(d) = f.parent() { let _ = std::fs::create_dir_all(d); }
    let tmp = f.with_extension("part");
    if serde_json::to_vec(&keep).is_ok_and(|b| std::fs::write(&tmp, b).is_ok()) { let _ = std::fs::rename(&tmp, f); }
}
fn links(app: &AppHandle) -> std::sync::MutexGuard<'static, Links> {
    RESOLVED.get_or_init(|| std::sync::Mutex::new(links_file(app).map(|f| read_links(&f, now())).unwrap_or_default())).lock().unwrap_or_else(|e| e.into_inner())
}
/// The link already read for a video and its type, while it is valid.
fn known_link(app: &AppHandle, url: &str) -> Option<(String, String)> { links(app).get(url).filter(|e| now() < e.2).map(|e| (e.0.clone(), e.1.clone())) }
/// How long a resolved googlevideo link is trusted: its own `expire=` minus a margin, at most 4 h.
fn link_ttl(direct: &str) -> u64 {
    let exp = direct.split(['?', '&']).find_map(|kv| kv.strip_prefix("expire=")).and_then(|v| v.parse::<u64>().ok());
    exp.map(|e| e.saturating_sub(now()).saturating_sub(20 * 60)).unwrap_or(4 * 3600).min(4 * 3600)
}
/// "ext opens link" as yt-dlp printed it. `opens`: when the link starts to answer (a new one is refused for a few seconds), 0 = already.
fn stream_line(l: &str) -> Option<(&str, u64, &str)> {
    let mut p = l.split_whitespace();
    let (ext, opens, u) = (p.next()?, p.next()?, p.next()?);
    Some((ext, opens.parse::<f64>().map(|x| x.max(0.0).ceil() as u64).unwrap_or(0), u))
}
#[tauri::command]
pub async fn yt_stream(app: AppHandle, url: String, fresh: Option<bool>) -> Result<String, String> {
    guard()?;
    let url = video_url(&url).ok_or("link de vídeo inválido")?;
    tauri::async_runtime::spawn_blocking(move || {
        if fresh.unwrap_or(false) { links(&app).remove(&url); }
        let (direct, mime, opens) = match known_link(&app, &url) {
            Some(h) => (h.0, h.1, 0),
            None => {
                let bin = ensure(&app)?;
                let mut found = None;
                let mut fails = attempt(&app);
                while let Some(t) = fails.next() {
                    let sess = session_for(&app, t);
                    if t.login && sess.is_none() { continue; }
                    let mut args = stream_args(yt_args(&app, &BASE, t, sess.as_ref()));
                    args.extend(["-f", STREAM_FMT, "--print", "%(ext)s %(available_at)s %(url)s"].iter().chain(&CAPS_PRINT).chain(&["--", url.as_str()]).map(|x| x.to_string()));
                    let err = match run_try(&bin, &args, sess.as_ref(), 30) {
                        Ok(out) => {
                            let text = String::from_utf8_lossy(&out.stdout).into_owned();
                            note_caps(&url, &text); // the captions come in the same answer: no second question later
                            if let Some(l) = text.lines().find(|l| !l.starts_with(CAPS_MARK) && l.contains("http")) { learn(&app, t, fails.refused); found = Some(l.to_string()); break; }
                            last_error(&out.stderr, "sem áudio disponível")
                        }
                        Err(e) => e,
                    };
                    fails.renew(t, crate::ytlogin::copy_ended(&app));
                    if !fails.add(t, err) { break; }
                    ensure_qjs(&app); // first block on a machine without a JS engine: get one before the next try
                }
                let line = match found { Some(l) => l, None => return Err(give_up(&app, fails)) };
                let (ext, opens, u) = stream_line(&line).ok_or("resposta inesperada do yt-dlp")?;
                let mime = if ext == "m4a" || ext == "mp4" { "audio/mp4" } else { "audio/webm" }.to_string();
                let u = u.to_string();
                let mut c = links(&app);
                c.insert(url.clone(), (u.clone(), mime.clone(), now() + link_ttl(&u)));
                if let Some(f) = links_file(&app) { write_links(&f, &c, now()); }
                (u, mime, opens)
            }
        };
        crate::stream::publish(direct, &mime, opens)
    }).await.map_err(|e| e.to_string())?
}

// ---------------------------------------------------------------- captions: when each line is sung in this very video
const CAPS_MARK: &str = "caps ";
const CAPS_PRINT: [&str; 2] = ["--print", "caps {\"l\":%(language)j,\"s\":%(subtitles)j,\"a\":%(automatic_captions)j}"];
/// Video → its captions file (None = it has none). Links expire in hours; the app rarely runs that long on one song.
static CAPS: std::sync::Mutex<Vec<(String, CapsLinks, u64)>> = std::sync::Mutex::new(Vec::new());
/// Until when no captions are asked for: the site said "too many requests", and insisting makes it last longer.
static CAPS_REST: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
/// Links to the captions people wrote and to the automatic ones.
type CapsLinks = (Option<String>, Option<String>);
/// What yt-dlp printed. It says NA, which is no JSON, for whatever the video doesn't have (written captions, a language).
fn caps_info(out: &str) -> Option<Value> {
    let mut s = out.lines().find_map(|l| l.strip_prefix(CAPS_MARK))?.trim().to_string();
    for k in ["l", "s", "a"] { for end in [",", "}"] { s = s.replacen(&format!("\"{k}\":NA{end}"), &format!("\"{k}\":null{end}"), 1); } }
    serde_json::from_str(&s).ok()
}
fn note_caps(url: &str, out: &str) -> Option<CapsLinks> {
    let link = caps_links(&caps_info(out)?);
    let mut c = CAPS.lock().unwrap_or_else(|e| e.into_inner());
    c.retain(|x| x.0 != url && x.2 + 3 * 3600 > now());
    if c.len() >= 60 { c.remove(0); }
    c.push((url.to_string(), link.clone(), now()));
    Some(link)
}
/// The captions in the language that is sung, written and automatic. Translations don't count.
fn caps_links(info: &Value) -> CapsLinks {
    let base = |k: &str| k.split('-').next().unwrap_or("").to_ascii_lowercase();
    let file = |v: &Value| v.as_array()?.iter().find(|f| f["ext"] == "json3")?["url"].as_str().filter(|u| caps_url_ok(u)).map(String::from);
    let (none, orig) = (serde_json::Map::new(), "-orig");
    let subs = info["s"].as_object().unwrap_or(&none);
    let auto = info["a"].as_object().unwrap_or(&none);
    let heard = auto.keys().find(|k| k.ends_with(orig));
    let lang = info["l"].as_str().map(base).or_else(|| heard.map(|k| base(k)));
    let written = subs.iter().filter(|(k, _)| *k != "live_chat").collect::<Vec<_>>();
    let own = match &lang {
        Some(l) => written.iter().find(|(k, _)| base(k) == *l),
        None => written.first().filter(|_| written.len() == 1),
    };
    let own = own.and_then(|(_, v)| file(v));
    // heard in another language than the song's: the machine misheard it
    let heard = heard.filter(|k| own.is_none() || lang.as_ref().is_none_or(|l| base(k) == *l)).and_then(|k| file(&auto[k]));
    (own, heard)
}
fn caps_url_ok(u: &str) -> bool {
    tauri::Url::parse(u).is_ok_and(|u| https_to(&u, |h| h == "www.youtube.com") && u.path() == "/api/timedtext")
}
/// One caption: when (ms), how long, and its pieces, each with how long after the start it comes.
type Caption = (u64, u64, Vec<(u64, String)>);
fn captions_of(j: &Value) -> Vec<Caption> {
    let n = |v: &Value| v.as_u64().unwrap_or(0);
    j["events"].as_array().into_iter().flatten().filter_map(|e| {
        let segs: Vec<_> = e["segs"].as_array()?.iter().take(200).map(|s| (n(&s["tOffsetMs"]), s["utf8"].as_str().unwrap_or("").chars().take(400).collect::<String>())).collect();
        segs.iter().any(|s| !s.1.trim().is_empty()).then(|| (n(&e["tStartMs"]), n(&e["dDurationMs"]), segs))
    }).take(20_000).collect()
}
#[derive(serde::Serialize)]
pub struct Captions { written: Vec<Caption>, heard: Vec<Caption> }
/// What a video says and when, from its captions (local/cut.js reads them); empty when it has none.
#[tauri::command]
pub async fn yt_captions(app: AppHandle, url: String) -> Result<Captions, String> {
    guard()?;
    let url = video_url(&url).ok_or("link de vídeo inválido")?;
    tauri::async_runtime::spawn_blocking(move || {
        let known = CAPS.lock().unwrap_or_else(|e| e.into_inner()).iter().find(|x| x.0 == url && x.2 + 3 * 3600 > now()).map(|x| x.1.clone());
        let (written, heard) = match known {
            Some(l) => l,
            None => { // played from a kept link: ask once, with the first try only (it is an extra, never worth insisting)
                let t = attempt(&app).next().filter(|t| t.login || access(&app).blocks == 0).ok_or("sem legenda")?;
                let bin = ensure(&app)?;
                let sess = session_for(&app, t);
                let mut args = stream_args(yt_args(&app, &BASE, t, sess.as_ref()));
                args.extend(["--skip-download", "--ignore-no-formats-error"].iter().chain(&CAPS_PRINT).chain(&["--", url.as_str()]).map(|x| x.to_string()));
                let out = run_try(&bin, &args, sess.as_ref(), 30)?;
                let text = String::from_utf8_lossy(&out.stdout);
                note_caps(&url, &text).ok_or("sem legenda")?
            }
        };
        let read = |link: &str| -> Result<Vec<Caption>, String> {
            if now() < CAPS_REST.load(std::sync::atomic::Ordering::Relaxed) { return Err("legendas em pausa".into()); }
            let ok = |u: &tauri::Url| caps_url_ok(u.as_str());
            let (r, _) = follow(tauri::Url::parse(link).map_err(|e| e.to_string())?, ok, |x| http_strict().get(x).call().map_err(Box::new)).map_err(|e| {
                if matches!(&e, Hop::Http(h) if matches!(**h, ureq::Error::Status(429, _))) { CAPS_REST.store(now() + 15 * 60, std::sync::atomic::Ordering::Relaxed); }
                "sem legenda"
            })?;
            let mut buf = vec![];
            std::io::Read::read_to_end(&mut r.into_reader().take(8 * 1024 * 1024), &mut buf).map_err(|e| e.to_string())?;
            Ok(captions_of(&serde_json::from_slice(&buf).map_err(|_| "sem legenda")?))
        };
        let own = written.as_deref().map(&read);
        let auto = heard.as_deref().map(&read);
        match (own, auto) { // one of them is enough
            (Some(Err(e)), None) | (None, Some(Err(e))) | (Some(Err(e)), Some(Err(_))) => Err(e),
            (a, b) => Ok(Captions { written: a.and_then(Result::ok).unwrap_or_default(), heard: b.and_then(Result::ok).unwrap_or_default() }),
        }
    }).await.map_err(|e| e.to_string())?
}

fn safe_name(s: &str) -> String {
    let n: String = s.chars().map(|c| if r#"\/:*?"<>|"#.contains(c) || c.is_control() { '_' } else { c }).collect();
    let n = n.trim().trim_end_matches('.').chars().take(120).collect::<String>();
    let stem = n.split('.').next().unwrap_or("").trim().to_ascii_uppercase();
    let reserved = ["CON", "PRN", "AUX", "NUL"].contains(&stem.as_str()) || ((stem.starts_with("COM") || stem.starts_with("LPT")) && stem.len() == 4 && stem.as_bytes()[3].is_ascii_digit());
    if n.is_empty() { "musica".into() } else if reserved { format!("_{n}") } else { n }
}

/// Fetch the audio of a video: save=false → streaming cache (reused), save=true → Music/RizeTune/<name>.
/// Progress goes out as "yt-progress" { key, p }.
#[tauri::command]
pub async fn yt_audio(app: AppHandle, url: String, save: bool, name: String, key: String) -> Result<String, String> {
    guard()?;
    let url = video_url(&url).ok_or("link de vídeo inválido")?;
    tauri::async_runtime::spawn_blocking(move || {
        let id: String = url.split(['=', '/', '&', '?']).filter(|p| p.len() == 11).last().unwrap_or("x").chars().filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_').collect();
        let (dir, base) = if save { (music_dir(&app)?, safe_name(&name)) } else { (cache_dir(&app)?, id.clone()) };
        if let Some(hit) = finished(&dir, &base) { return Ok(hit.to_string_lossy().into_owned()); }
        // saving a song that was just streamed: copy it from the cache instead of fetching it again
        if save {
            if let Ok(cache) = cache_dir(&app) {
                if let Some(c) = finished(&cache, &id) {
                    let dest = dir.join(format!("{base}.{}", c.extension().unwrap().to_string_lossy()));
                    if std::fs::copy(&c, &dest).is_ok() { let _ = app.emit("yt-progress", json!({ "key": key, "p": 1.0 })); return Ok(dest.to_string_lossy().into_owned()); }
                }
            }
        }
        // ... or from the link it is playing from: what was read once is not asked again
        if let Some((direct, mime)) = known_link(&app, &url).filter(|_| save) {
            let dest = dir.join(format!("{base}.{}", if mime == "audio/mp4" { "m4a" } else { "webm" }));
            if save_link(&direct, &dest, |p| { let _ = app.emit("yt-progress", json!({ "key": key, "p": p })); }).is_ok() { return Ok(dest.to_string_lossy().into_owned()); }
        }
        let bin = ensure(&app)?;
        let tpl = dir.join(format!("{}.%(ext)s", base.replace('%', "%%"))); // "100% Pure Love" is a title, not a template
        let mut fails = attempt(&app);
        while let Some(t) = fails.next() {
        let sess = session_for(&app, t);
        if t.login && sess.is_none() { continue; }
        let base_args = yt_args(&app, &BASE, t, sess.as_ref());
        let mut child = cmd(&bin)
            .args(for_try(&base_args, t.login))
            // the same best audio as streaming: Opus ~130-160 kb/s (itag 251) on Windows, AAC 128 kb/s (140) elsewhere
            .args(["-f", STREAM_FMT, "--encoding", "utf-8", "--newline", "--no-mtime", "--retries", "3", "--fragment-retries", "3",
                   "--progress", "--progress-template", "download:P %(progress._percent_str)s", "--print", "after_move:filepath",
                   "-o", &tpl.to_string_lossy(), "--", &url])
            .stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()).spawn().map_err(|e| e.to_string())?;
        let (so, mut se) = (child.stdout.take().unwrap(), child.stderr.take().unwrap());
        let child = Kid::new(child);
        // stderr is drained on its own thread: a chatty yt-dlp filling that pipe would otherwise block before it
        // closes stdout, and both sides would wait forever
        let errs = std::thread::spawn(move || { let mut v = vec![]; let _ = std::io::Read::read_to_end(&mut se, &mut v); v });
        let (tx, rx) = std::sync::mpsc::channel::<Vec<u8>>();
        std::thread::spawn(move || {
            for l in BufReader::new(so).split(b'\n').map_while(Result::ok) { if tx.send(l).is_err() { break; } }
        });
        let end = std::time::Instant::now() + DOWNLOAD_MAX;
        let mut path = None;
        let mut timed_out = false;
        loop {
            match rx.recv_timeout(end.saturating_duration_since(std::time::Instant::now())) {
                Ok(raw) => match progress_line(&raw) {
                    Line::Progress(v) => { let _ = app.emit("yt-progress", json!({ "key": key, "p": v })); }
                    Line::Path(p) => path = Some(p),
                    Line::Other => {}
                },
                Err(std::sync::mpsc::RecvTimeoutError::Timeout) => { timed_out = true; child.kill(); break; }
                Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => break,
            }
        }
        let ok = !timed_out && child.get().wait().map(|s| s.success()).unwrap_or(false);
        // after a timeout the reader is left behind: a grandchild (the JS engine) may still hold the pipe open
        let err = if timed_out { String::new() } else { String::from_utf8_lossy(&errs.join().unwrap_or_default()).into_owned() };
        if let Some(s) = &sess { note_session(s, err.as_bytes(), ok); }
        if !save { prune_cache(&dir); }
        if !ok { // never leave half a song behind
            if let Ok(rd) = std::fs::read_dir(&dir) {
                for p in rd.flatten().map(|e| e.path()) {
                    let n = p.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
                    if n.starts_with(&format!("{base}.")) && (n.ends_with(".part") || n.ends_with(".ytdl") || n.contains(".part-Frag")) { let _ = std::fs::remove_file(&p); }
                }
            }
        }
        let msg = if timed_out { "o download demorou demais (timeout)".to_string() } else { last_error(err.as_bytes(), "não consegui baixar o áudio") };
        // the printed path is the reliable answer; if it got mangled on the way, the file is still <base>.<ext>
        let path = path.filter(|p| Path::new(p).exists()).or_else(|| ok.then(|| finished(&dir, &base)).flatten().map(|p| p.to_string_lossy().into_owned()));
        if !ok { fails.renew(t, crate::ytlogin::copy_ended(&app)); }
        match path {
            Some(p) if ok => { learn(&app, t, fails.refused); return Ok(p); }
            _ if fails.add(t, msg) => ensure_qjs(&app), // YouTube challenged this network: other clients
            _ => break,
        }
        }
        Err(give_up(&app, fails))
    }).await.map_err(|e| e.to_string())?
}

/// Save what a resolved link points at, in the same pieces the player asks for.
fn save_link(direct: &str, dest: &Path, progress: impl Fn(f64)) -> Result<(), String> {
    let tmp = PathBuf::from(format!("{}.part", dest.to_string_lossy()));
    let fetch = || -> Result<(), String> {
        let mut f = std::fs::File::create(&tmp).map_err(|e| e.to_string())?;
        let (mut at, mut total) = (0u64, None);
        while total.is_none_or(|t| at < t) {
            let r = crate::stream::piece(direct, at).map_err(|e| e.to_string())?;
            let (from, size) = r.header("Content-Range").and_then(|v| v.strip_prefix("bytes ")?.split_once('/'))
                .and_then(|(span, t)| Some((span.split_once('-')?.0.parse::<u64>().ok()?, t.parse::<u64>().ok()?))).ok_or("resposta sem tamanho")?;
            if from != at || total.is_some_and(|t| t != size) { return Err("resposta fora de ordem".into()); }
            let n = std::io::copy(&mut r.into_reader(), &mut f).map_err(|e| e.to_string())?;
            if n == 0 { return Err("o download parou no meio".into()); }
            (at, total) = (at + n, Some(size));
            progress(at as f64 / size.max(1) as f64);
        }
        if total == Some(at) { Ok(()) } else { Err("tamanho inesperado".into()) }
    };
    let r = fetch().and_then(|()| std::fs::rename(&tmp, dest).map_err(|e| e.to_string()));
    if r.is_err() { let _ = std::fs::remove_file(&tmp); } // never leave half a song behind
    r
}

/// The longest a single download may take (a stalled one is killed rather than spinning forever).
const DOWNLOAD_MAX: std::time::Duration = std::time::Duration::from_secs(15 * 60);

/// A finished `<base>.<ext>` in `dir` (not a .part / .ytdl leftover).
fn finished(dir: &Path, base: &str) -> Option<PathBuf> {
    std::fs::read_dir(dir).ok()?.flatten().map(|e| e.path())
        .find(|p| p.file_stem().is_some_and(|s| s == base) && p.extension().is_some_and(|x| x != "part" && x != "ytdl"))
}

#[derive(Debug, PartialEq)]
enum Line { Progress(f64), Path(String), Other }
/// One line of yt-dlp's stdout: "P  42.0%" progress, or the final file path. Bytes, not text: a stray non-UTF-8
/// byte must not end the reading.
fn progress_line(raw: &[u8]) -> Line {
    let line = String::from_utf8_lossy(raw);
    let line = line.trim_end_matches(['\r', '\n']);
    if let Some(p) = line.strip_prefix("P ") {
        return p.trim().trim_end_matches('%').parse::<f64>().map(|v| Line::Progress(v / 100.0)).unwrap_or(Line::Other);
    }
    if line.trim().is_empty() { Line::Other } else { Line::Path(line.trim().to_string()) }
}

/// Streaming cache stays under ~600 MB: oldest songs go first.
fn prune_cache(dir: &Path) {
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    let mut files: Vec<(std::time::SystemTime, u64, PathBuf)> = rd.flatten()
        .filter_map(|e| { let m = e.metadata().ok()?; Some((m.modified().ok()?, m.len(), e.path())) }).collect();
    let mut total: u64 = files.iter().map(|f| f.1).sum();
    files.sort_by_key(|f| f.0);
    for (_, len, p) in files {
        if total <= 600 * 1024 * 1024 { break; }
        if std::fs::remove_file(&p).is_ok() { total -= len; }
    }
}

pub(crate) fn inside(app: &AppHandle, p: &Path) -> bool {
    let Ok(p) = p.canonicalize() else { return false };
    [cache_dir(app), music_dir(app)].into_iter().flatten().filter_map(|d| d.canonicalize().ok()).any(|d| p.starts_with(d))
}

/// Bytes of a cached / downloaded song (only from the app's own folders).
#[tauri::command]
pub async fn read_audio(app: AppHandle, path: String) -> Result<tauri::ipc::Response, String> {
    guard()?;
    let p = PathBuf::from(&path);
    if !inside(&app, &p) { return Err("fora das pastas do app".into()); }
    let bytes = tauri::async_runtime::spawn_blocking(move || std::fs::read(p)).await.map_err(|e| e.to_string())?.map_err(|e| e.to_string())?;
    Ok(tauri::ipc::Response::new(bytes))
}

/// Songs in Music/RizeTune (the "Baixadas" source of the library).
#[tauri::command]
pub async fn dl_list(app: AppHandle) -> Result<Value, String> {
    guard()?;
    tauri::async_runtime::spawn_blocking(move || list_downloads(&app)).await.map_err(|e| e.to_string())?
}
fn list_downloads(app: &AppHandle) -> Result<Value, String> {
    let dir = music_dir(app)?;
    let mut out = vec![];
    for e in std::fs::read_dir(&dir).map_err(|e| e.to_string())?.flatten() {
        let p = e.path();
        let ext = p.extension().and_then(|x| x.to_str()).unwrap_or("").to_lowercase();
        if !["m4a", "mp3", "opus", "webm", "ogg", "flac", "wav", "aac"].contains(&ext.as_str()) { continue; }
        let Ok(m) = e.metadata() else { continue };
        let mtime = m.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as u64).unwrap_or(0);
        out.push(json!({ "path": p.to_string_lossy(), "name": p.file_name().map(|n| n.to_string_lossy().into_owned()), "size": m.len(), "mtime": mtime }));
    }
    Ok(json!({ "dir": dir.to_string_lossy(), "files": out }))
}

#[tauri::command]
pub async fn dl_delete(app: AppHandle, path: String) -> Result<(), String> {
    guard()?;
    tauri::async_runtime::spawn_blocking(move || {
        let p = PathBuf::from(&path);
        let Ok(dir) = music_dir(&app)?.canonicalize() else { return Err("pasta não encontrada".into()) };
        if !p.canonicalize().is_ok_and(|c| c.starts_with(&dir)) { return Err("fora da pasta de downloads".into()); }
        std::fs::remove_file(p).map_err(|e| e.to_string())
    }).await.map_err(|e| e.to_string())?
}

#[tauri::command]
pub fn dl_open(app: AppHandle) -> Result<(), String> {
    guard()?;
    let dir = music_dir(&app)?;
    #[cfg(windows)]
    let prog = "explorer";
    #[cfg(not(windows))]
    let prog = "xdg-open";
    Command::new(prog).arg(dir).spawn().map(|_| ()).map_err(|e| e.to_string())
}

const IMAGE_HOSTS: [&str; 11] = ["i.ytimg.com", "i9.ytimg.com", "cdn-images.dzcdn.net", "e-cdns-images.dzcdn.net", "lh3.googleusercontent.com", "yt3.ggpht.com",
    "i.scdn.co", "image-cdn-ak.spotifycdn.com", "image-cdn-fa.spotifycdn.com", "mosaic.scdn.co", "api.deezer.com"];
/// Cover art hosts (Deezer / YouTube / Spotify / Apple's is1..is5-ssl.mzstatic.com), checked on every redirect too:
/// api.deezer.com/…/image answers with a redirect to the CDN.
pub(crate) fn image_url_ok(u: &tauri::Url) -> bool {
    https_to(u, |h| IMAGE_HOSTS.contains(&h) || (h.starts_with("is") && h.ends_with(".mzstatic.com")))
}

/// Cover art for downloads (album art from Deezer / YouTube thumbnails only).
#[tauri::command]
pub async fn fetch_image(url: String) -> Result<tauri::ipc::Response, String> {
    guard()?;
    let mut u = tauri::Url::parse(url.trim()).map_err(|_| "imagem de origem não permitida")?;
    u.set_fragment(None);
    if !image_url_ok(&u) { return Err("imagem de origem não permitida".into()); }
    tauri::async_runtime::spawn_blocking(move || {
        let (r, _) = follow(u, image_url_ok, |x| http_strict().get(x).call().map_err(Box::new)).map_err(|h| match h {
            Hop::Http(e) => e.to_string(),
            Hop::Refused(_) => "imagem de origem não permitida".to_string(),
            Hop::Bad(e) => e,
        })?;
        let mut buf = vec![];
        std::io::Read::read_to_end(&mut r.into_reader().take(8 * 1024 * 1024), &mut buf).map_err(|e| e.to_string())?;
        Ok(tauri::ipc::Response::new(buf))
    }).await.map_err(|e| e.to_string())?
}

/// Deezer's public catalog API (search, album, playlist pages), fetched here instead of as a <script> in the page.
#[tauri::command]
pub async fn dz_api(path: String) -> Result<Value, String> {
    guard()?;
    let ok = path.len() < 600 && !path.contains("..") && !path.contains("://")
        && ["search?", "album/", "playlist/", "track/", "artist/", "chart/"].iter().any(|p| path.starts_with(p))
        && path.chars().all(|c| c.is_ascii_alphanumeric() || "/?&=%_.-+:\"'*~!()".contains(c));
    if !ok { return Err("consulta ao Deezer inválida".into()); }
    tauri::async_runtime::spawn_blocking(move || {
        http().get(&format!("https://api.deezer.com/{path}")).call().map_err(|e| e.to_string())?.into_json::<Value>().map_err(|e| e.to_string())
    }).await.map_err(|e| e.to_string())?
}
use std::io::Read as _;

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn canonical_video_urls() {
        let w = Some("https://www.youtube.com/watch?v=mtawrvojDyU".to_string());
        assert_eq!(video_url("https://www.youtube.com/watch?v=mtawrvojDyU&list=RDx&t=3"), w);
        assert_eq!(video_url("https://music.youtube.com/watch?v=mtawrvojDyU"), w);
        assert_eq!(video_url("https://youtu.be/mtawrvojDyU?si=abc"), w);
        assert_eq!(video_url("https://www.youtube.com/shorts/mtawrvojDyU"), w);
        assert_eq!(video_url("https://www.youtube.com/@channel/videos"), None);
        assert_eq!(video_url("https://www.youtube.com/playlist?list=PL123"), None);
        assert_eq!(video_url("https://evil.com/watch?v=mtawrvojDyU"), None);
        assert_eq!(video_url("https://www.youtube.com/watch?v=mtawrvojDyU --exec x"), None);
    }
    #[test]
    fn captions_are_the_sung_language() {
        let f = |n: &str| serde_json::json!([{ "ext": "vtt", "url": "x" }, { "ext": "json3", "url": format!("https://www.youtube.com/api/timedtext?n={n}") }]);
        let name = |u: Option<String>| u.map(|u| u.rsplit('=').next().unwrap().to_string());
        let both = |v: Value| { let (w, h) = caps_links(&v); (name(w), name(h)) };
        let pick = |v: Value| { let (w, h) = both(v); w.or(h) };
        let auto = serde_json::json!({ "pt": f("tr"), "en-orig": f("heard"), "en": f("same") });
        assert_eq!(pick(serde_json::json!({ "l": "en", "s": { "de": f("de"), "en-GB": f("own"), "live_chat": f("chat") }, "a": auto })).as_deref(), Some("own"));
        assert_eq!(pick(serde_json::json!({ "l": null, "s": { "de": f("de"), "fr": f("fr") }, "a": auto })).as_deref(), Some("heard"));
        assert_eq!(pick(serde_json::json!({ "l": "en", "s": { "de": f("de") }, "a": auto })).as_deref(), Some("heard"));
        assert_eq!(pick(serde_json::json!({ "l": null, "s": { "live_chat": f("chat"), "ja": f("ja") }, "a": {} })).as_deref(), Some("ja"));
        assert_eq!(pick(serde_json::json!({ "l": "en", "s": {}, "a": null })), None);
        assert_eq!(pick(serde_json::json!({ "l": "en", "s": { "en": [{ "ext": "json3", "url": "https://evil.example/api/timedtext" }] }, "a": {} })), None);
        // both, when the machine heard the language that people wrote
        assert_eq!(both(serde_json::json!({ "l": "en", "s": { "en": f("own") }, "a": auto })), (Some("own".into()), Some("heard".into())));
        assert_eq!(both(serde_json::json!({ "l": "pt-BR", "s": { "pt-BR": f("own") }, "a": auto })), (Some("own".into()), None));
    }
    #[test]
    fn a_new_link_says_when_it_opens() {
        assert_eq!(stream_line("webm 1798251033 https://x/y"), Some(("webm", 1798251033, "https://x/y")));
        assert_eq!(stream_line("m4a NA https://x/y"), Some(("m4a", 0, "https://x/y")));
        assert_eq!(stream_line("m4a"), None);
    }
    #[test]
    fn a_video_without_written_captions_keeps_the_automatic_ones() { // yt-dlp prints NA there
        let u = "https://www.youtube.com/api/timedtext?n=heard";
        let auto = serde_json::json!({ "pt-orig": [{ "ext": "json3", "url": u }] });
        let out = |l: &str, s: &str| format!("webm https://x\n{CAPS_MARK}{{\"l\":{l},\"s\":{s},\"a\":{auto}}}\n");
        assert_eq!(caps_links(&caps_info(&out("\"pt\"", "NA")).unwrap()), (None, Some(u.to_string())));
        assert_eq!(caps_links(&caps_info(&out("NA", "NA")).unwrap()), (None, Some(u.to_string())));
        assert_eq!(caps_links(&caps_info(&format!("{CAPS_MARK}{{\"l\":NA,\"s\":NA,\"a\":NA}}")).unwrap()), (None, None));
        assert!(caps_info("webm https://x").is_none());
    }
    #[test]
    fn captions_become_timed_words() {
        let j = serde_json::json!({ "events": [{ "tStartMs": 100, "wWinId": 1 }, { "tStartMs": 900, "aAppend": 1, "segs": [{ "utf8": "\n" }] }, { "tStartMs": 1000, "dDurationMs": 700, "segs": [{ "utf8": "one" }, { "utf8": " two", "tOffsetMs": 300 }] }] });
        assert_eq!(captions_of(&j), vec![(1000, 700, vec![(0, "one".to_string()), (300, " two".to_string())])]);
        assert!(captions_of(&serde_json::json!({})).is_empty());
    }
    #[test]
    fn safe_file_names() {
        assert_eq!(safe_name("AC/DC - Back In Black"), "AC_DC - Back In Black");
        assert_eq!(safe_name("CON"), "_CON");
        assert_eq!(safe_name("nul.txt"), "_nul.txt");
        assert_eq!(safe_name("  ...  "), "musica");
        assert_eq!(safe_name("Com Você"), "Com Você");
    }
    #[test]
    fn image_hosts_are_parsed_not_prefixed() {
        let ok = |s: &str| tauri::Url::parse(s).is_ok_and(|u| image_url_ok(&u));
        assert!(ok("https://i.ytimg.com/vi/abc/hqdefault.jpg"));
        assert!(ok("https://is1-ssl.mzstatic.com/image/thumb/x/600x600bb.jpg"));
        assert!(ok("https://api.deezer.com/album/302127/image"));
        assert!(!ok("https://is@evil.example#.mzstatic.com/x"));
        assert!(!ok("https://is.evil.example/#.mzstatic.com"));
        assert!(!ok("https://i.ytimg.com@evil.example/x.jpg"));
        assert!(!ok("https://user:pw@i.ytimg.com/x.jpg"));
        assert!(!ok("http://i.ytimg.com/x.jpg"));
        assert!(!ok("https://i.ytimg.com:8443/x.jpg"));
        assert!(!ok("https://i.ytimg.com.evil.example/x.jpg"));
        assert!(!ok("https://evilmzstatic.com/x.jpg"));
    }
    fn resp(raw: &str) -> ureq::Response { raw.parse().unwrap() }
    #[test]
    fn redirects_are_checked_hop_by_hop() {
        let start = tauri::Url::parse("https://api.deezer.com/album/1/image").unwrap();
        let seen = std::cell::RefCell::new(vec![]);
        // a redirect to an allowed CDN is followed (relative Location too)
        let r = follow(start.clone(), image_url_ok, |u| {
            seen.borrow_mut().push(u.to_string());
            Ok(match seen.borrow().len() {
                1 => resp("HTTP/1.1 302 Found\r\nLocation: https://cdn-images.dzcdn.net/images/cover/x/500x500.jpg\r\n\r\n"),
                2 => resp("HTTP/1.1 301 Moved\r\nLocation: /images/cover/y.jpg#frag\r\n\r\n"),
                _ => resp("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"),
            })
        });
        let (r, at) = r.ok().unwrap();
        assert_eq!(r.status(), 200);
        assert_eq!(at.as_str(), "https://cdn-images.dzcdn.net/images/cover/y.jpg");
        assert_eq!(seen.borrow().len(), 3);
        // a redirect anywhere else is refused before it is requested
        let calls = std::cell::Cell::new(0);
        let r = follow(start.clone(), image_url_ok, |_| { calls.set(calls.get() + 1); Ok(resp("HTTP/1.1 302 Found\r\nLocation: http://169.254.169.254/latest\r\n\r\n")) });
        assert!(matches!(r, Err(Hop::Refused(u)) if u.host_str() == Some("169.254.169.254")));
        assert_eq!(calls.get(), 1);
        // a redirect loop ends
        let r = follow(start, image_url_ok, |_| Ok(resp("HTTP/1.1 302 Found\r\nLocation: https://i.ytimg.com/a\r\n\r\n")));
        assert!(matches!(r, Err(Hop::Bad(_))));
    }
    #[test]
    fn ytdlp_output_lines() {
        assert_eq!(progress_line(b"P  42.5%\r"), Line::Progress(0.425));
        assert_eq!(progress_line(b"P N/A"), Line::Other);
        assert_eq!(progress_line(b"   "), Line::Other);
        assert_eq!(progress_line("C:\\Users\\Zé\\Music\\RizeTune\\Coração.opus\r".as_bytes()), Line::Path("C:\\Users\\Zé\\Music\\RizeTune\\Coração.opus".into()));
        // cp1252 bytes (an old yt-dlp ignoring --encoding) still give a line instead of ending the read
        assert!(matches!(progress_line(b"C:\\M\\Cora\xe7\xe3o.opus"), Line::Path(_)));
    }
    #[test]
    fn finished_download_is_found_by_name() {
        let d = std::env::temp_dir().join(format!("rizetune-dl-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        std::fs::write(d.join("Coração.opus.part"), b"x").unwrap();
        assert_eq!(finished(&d, "Coração"), None);
        std::fs::write(d.join("Coração.opus"), b"x").unwrap();
        assert_eq!(finished(&d, "Coração"), Some(d.join("Coração.opus")));
        let _ = std::fs::remove_dir_all(&d);
    }
    #[test]
    fn link_lifetime_follows_expire() {
        let soon = format!("https://x.googlevideo.com/videoplayback?expire={}&id=1", now() + 3600);
        let t = link_ttl(&soon);
        assert!(t > 2300 && t <= 2400, "{t}");
        assert_eq!(link_ttl("https://x.googlevideo.com/videoplayback?id=1"), 4 * 3600);
        assert_eq!(link_ttl(&format!("https://x/v?expire={}", now() + 100)), 0);
    }
}

/// A short public video that has been on YouTube since 2005: the diagnostics test plays its audio link, nothing else.
const DIAG_VIDEO: &str = "https://www.youtube.com/watch?v=jNQXAC9IVRw";
/// Ajustes → Diagnóstico do YouTube: which engines this PC has, the last error, and (test=true) a real try of each
/// YouTube client in the same order playback uses. Sends nothing anywhere except the test request to YouTube.
#[tauri::command]
pub async fn yt_diag(app: AppHandle, test: Option<bool>) -> Result<Value, String> {
    guard()?;
    tauri::async_runtime::spawn_blocking(move || {
        let dir = bin_dir(&app)?;
        let installed = bin_path(&app).is_ok_and(|b| b.exists());
        if test.unwrap_or(false) { ensure_qjs(&app); } // a test without the engine would only show the old problem
        let qjs = qjs_path(&app).is_ok_and(|q| q.exists());
        let (deno, node) = (deno_version(), node_version());
        let engine = if deno.is_some() { "deno" } else if node_ok() { "node" } else if qjs { "quickjs" } else { "none" };
        let mut results = vec![];
        if test.unwrap_or(false) {
            let bin = ensure(&app)?;
            let mut blocked = false;
            for (i, t) in tries(&app).into_iter().enumerate() {
                let started = std::time::Instant::now();
                let sess = session_for(&app, t);
                if t.login && sess.is_none() { continue; }
                let mut args = yt_args(&app, &BASE, t, sess.as_ref());
                args.extend(["-f", STREAM_FMT, "--print", "%(ext)s", "--", DIAG_VIDEO].iter().map(|x| x.to_string()));
                let (ok, error) = match run_try(&bin, &args, sess.as_ref(), 30) {
                    Ok(out) if out.status.success() && !out.stdout.is_empty() => (true, String::new()),
                    Ok(out) => (false, last_error(&out.stderr, "falhou")),
                    Err(e) => (false, e),
                };
                blocked |= !t.login && bot_blocked(&error);
                let label = if t.login { "sua conta do Google" } else { t.clients.map(|c| c.trim_start_matches("youtube:player_client=")).unwrap_or("padrão") };
                results.push(json!({ "n": i + 1, "clients": label, "login": t.login,
                                   "ok": ok, "error": error, "ms": started.elapsed().as_millis() as u64 }));
                if ok { learn(&app, t, blocked); blocked = false; break; }
            }
            if blocked { refuse(&app); }
        }
        let last = LAST_ERR.lock().unwrap_or_else(|e| e.into_inner()).clone();
        Ok(json!({
            "ytdlp": installed.then(|| std::fs::read_to_string(dir.join("ytdlp.version")).unwrap_or_default().trim().to_string()),
            "engine": engine, "deno": deno, "node": node, "quickjs": qjs,
            "lastError": last.as_ref().map(|l| l.1.clone()), "lastErrorAgo": last.map(|l| now().saturating_sub(l.0)),
            "tries": results, "loggedIn": crate::ytlogin::usable(&app), "ended": crate::ytlogin::ended(&app), "rest": resting(&app),
        }))
    }).await.map_err(|e| e.to_string())?
}

#[cfg(test)]
mod bot_tests {
    use super::*;
    #[test]
    fn bot_check_is_recognised() {
        assert!(bot_blocked("[youtube] abc: Sign in to confirm you\u{2019}re not a bot. Use --cookies-from-browser"));
        assert!(bot_blocked("Sign in to confirm you're not a bot"));
        assert!(!bot_blocked("Video unavailable. This video is private"));
        assert!(!bot_blocked("Requested format is not available"));
        assert!(!bot_blocked("Sign in to confirm your age. This video may be inappropriate for some users."));
    }
    #[test]
    fn signed_in_runs_keep_the_warnings() {
        let a: Vec<String> = ["--ignore-config", "--no-warnings", "-J"].map(String::from).to_vec();
        assert_eq!(for_try(&a, true), ["--ignore-config", "-J"]);
        assert_eq!(for_try(&a, false).len(), 3);
    }
    #[test]
    fn a_block_is_not_hidden_by_the_next_client() {
        let bot = "[youtube] abc: Sign in to confirm you're not a bot";
        let run = |errs: &[&str], logged_in: bool| {
            let mut f = Tries::new(order(logged_in, Access::default(), 1_000_000));
            let mut ran = vec![];
            for e in errs { let Some(t) = f.next() else { break }; ran.push(t); if !f.add(t, e.to_string()) { break; } }
            (ran, f.error())
        };
        let (ran, e) = run(&[bot, "[youtube] abc: Requested format is not available", "o servidor de áudio demorou para responder (timeout)"], false);
        assert_eq!((ran.len(), e.as_str()), (3, bot));
        // without a block, the first refusal is final: other clients would say the same
        let private = "Video unavailable. This video is private";
        let (ran, e) = run(&[private; 4], false);
        assert_eq!((ran.len(), e.as_str()), (1, private));
        // ... but the account may see what anonymous access does not, unless the video is gone
        let (ran, _) = run(&[private; 4], true);
        assert!(ran.len() == 2 && ran[1].login);
        assert_eq!(run(&["Video unavailable. This video has been removed by the uploader"; 4], true).0.len(), 1);
        // an ended session is renewed and tried again, once
        let mut f = Tries::new(vec![Try { clients: None, login: true }]);
        let t = f.next().unwrap();
        f.renew(t, true);
        assert!(f.add(t, bot.into()) && f.next() == Some(t));
        f.renew(t, true);
        assert!(!f.add(t, bot.into()));
        // a session that stopped working never stands in the way of anonymous access
        assert_eq!(run(&[bot, "Requested format is not available", bot, bot], true).0.len(), 4);
    }
    #[test]
    fn songs_do_not_depend_on_the_session() {
        let (now, login, anon) = (1_000_000, Try { clients: None, login: true }, |i: usize| Try { clients: CLIENT_TRIES[i], login: false });
        let a = Access::default();
        assert_eq!(order(false, a, now), [anon(0), anon(1), anon(2)]);
        assert_eq!(order(true, a, now), [anon(0), anon(1), anon(2), login], "the session is the reserve");
        // refused without the account: it goes first for a while, then anonymous access gets another chance
        let b = a.learn(login, true, now);
        assert_eq!(order(true, b, now + 60), [login, anon(0), anon(1), anon(2)]);
        assert_eq!(b.learn(login, false, now + 60), b);
        assert_eq!(order(true, b, now + ACCESS_KEEP)[0], anon(0));
        assert_eq!(order(false, b, now + 60)[0], anon(0), "the session ended meanwhile");
        // the clients that got through go first, also for a while
        let c = b.learn(anon(1), true, now + 60);
        assert_eq!(order(true, c, now + 90), [anon(1), anon(0), anon(2), login]);
        assert_eq!(c.learn(anon(1), false, now + 90), c, "using it does not keep it forever");
        assert_eq!(order(false, c, now + 60 + ACCESS_KEEP)[0], anon(0));
        assert_eq!(order(false, Access { client: 9, at: now, ..a }, now).len(), 3, "a file from another version");
    }
    #[test]
    fn a_refused_network_is_left_alone() {
        let (now, home, vpn) = (1_000_000, "192.168.0.2".parse().ok(), "10.8.0.2".parse().ok());
        let left = |a: Access, login: bool, at: u64, net| a.allow(order(login, a, at), at, net).left.into_iter().collect::<Vec<_>>();
        let a = Access::default();
        assert_eq!((left(a, false, now, home).len(), a.resting(now, home)), (3, 0));
        let b = a.refuse(now, home);
        assert_eq!(b.resting(now, home), REST_MIN);
        assert_eq!(b.refuse(now + 5, home), b, "songs that were on their way");
        assert!(left(b, false, now + 60, home).is_empty(), "nothing is asked");
        assert!(bot_blocked(&b.allow(vec![], now + 60, home).error()), "and the song hears why");
        assert!(left(b, true, now + 60, home).iter().all(|t| t.login), "the account still works");
        assert_eq!(left(b, false, now + 60, vpn).len(), 3, "another network starts anew");
        assert_eq!(b.refuse(now + 60, vpn).blocks, 1);
        // after the rest one question is enough to know, each time with other clients
        let over = now + REST_MIN + 1;
        let first = left(b, false, over, home);
        let asked = |err: &str, login| { let mut t = b.allow(order(login, b, over), over, home); let a = t.next().unwrap(); t.add(a, err.into()); t.left.into_iter().collect::<Vec<_>>() };
        assert!(asked("Sign in to confirm you're not a bot", false).is_empty());
        assert!(matches!(asked("Sign in to confirm you're not a bot", true)[..], [Try { login: true, .. }]));
        assert_eq!(asked("Requested format is not available", false).len(), 2, "no answer about the network: the others say");
        let c = b.refuse(over, home);
        assert_eq!(c.resting(over, home), 2 * REST_MIN);
        let next = left(c, false, over + 2 * REST_MIN + 1, home);
        assert_ne!(next[0], first[0]);
        assert_eq!(b.resting(now - 86_400, home), 0, "the clock was set back");
        let mut d = c;
        for _ in 0..50 { d = d.refuse(d.rest + 1, home); }
        assert_eq!(d.resting(d.rest - REST_MAX, home), REST_MAX);
        assert_eq!(left(d, false, d.rest + ACCESS_KEEP + 1, home).len(), 3, "long ago");
        // one song that plays ends it
        let ok = d.learn(first[0], false, over);
        assert_eq!((ok.blocks, ok.resting(over, home)), (0, 0));
        // what an older version saved still opens
        assert_eq!(serde_json::from_str::<Access>(r#"{"client":1,"at":5,"refused":7}"#).unwrap(), Access { client: 1, at: 5, refused: 7, ..a });
    }
    #[test]
    fn a_song_that_is_playing_is_saved_from_its_link() {
        use std::io::Write;
        let song: Vec<u8> = (0..9_000_000u32).map(|i| i as u8).collect(); // three pieces
        let serve = |cut: bool| {
            let (l, song) = (std::net::TcpListener::bind("127.0.0.1:0").unwrap(), song.clone());
            let u = format!("http://{}/a", l.local_addr().unwrap());
            std::thread::spawn(move || for mut c in l.incoming().flatten() {
                let mut rd = BufReader::new(c.try_clone().unwrap());
                let (mut a, mut b) = (0usize, 0usize);
                loop {
                    let mut h = String::new();
                    if rd.read_line(&mut h).unwrap_or(0) == 0 || h == "\r\n" { break; }
                    if let Some(r) = h.trim().strip_prefix("Range: bytes=") { let (x, y) = r.split_once('-').unwrap(); (a, b) = (x.parse().unwrap(), y.parse::<usize>().unwrap().min(song.len() - 1)); }
                }
                if cut && a > 0 { let _ = c.write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"); continue; }
                let _ = c.write_all(format!("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes {a}-{b}/{}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", song.len(), b - a + 1).as_bytes());
                let _ = c.write_all(&song[a..=b]);
            });
            u
        };
        let d = std::env::temp_dir().join(format!("rizetune-link-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        let seen = std::cell::RefCell::new(vec![]);
        save_link(&serve(false), &d.join("a.webm"), |p| seen.borrow_mut().push(p)).unwrap();
        assert!(std::fs::read(d.join("a.webm")).unwrap() == song);
        assert!(seen.borrow().len() == 3 && seen.borrow().last() == Some(&1.0));
        assert!(save_link(&serve(true), &d.join("b.webm"), |_| {}).is_err());
        assert_eq!(std::fs::read_dir(&d).unwrap().count(), 1, "half a song is not left behind");
        let _ = std::fs::remove_dir_all(&d);
    }
    #[test]
    fn stream_skips_manifests_in_a_single_argument() {
        let s = |v: &[&str]| v.iter().map(|x| x.to_string()).collect::<Vec<_>>();
        assert_eq!(stream_args(s(&["-x"])), s(&["-x", "--extractor-args", "youtube:skip=hls,dash"]));
        assert_eq!(stream_args(s(&["--extractor-args", "youtube:player_client=a,b"])), s(&["--extractor-args", "youtube:player_client=a,b;skip=hls,dash"]));
    }
    #[test]
    fn saved_links_are_checked_when_read() {
        let f = std::env::temp_dir().join(format!("rizetune-links-{}.json", std::process::id()));
        let e = |u: &str, t: u64| (u.to_string(), "audio/webm".to_string(), t);
        let good = "https://rr1---sn-x.googlevideo.com/videoplayback?id=1";
        let l: Links = [("a".into(), e(good, 200)), ("old".into(), e(good, 50)), ("evil".into(), e("https://evil.example/a", 200)), ("lan".into(), e("http://192.168.0.1/", 200))].into();
        write_links(&f, &l, 100);
        let r = read_links(&f, 100);
        assert_eq!(r.len(), 1);
        assert_eq!(r["a"].0, good);
        assert!(read_links(&f, 300).is_empty());
        std::fs::write(&f, b"broken").unwrap();
        assert!(read_links(&f, 0).is_empty());
        let _ = std::fs::remove_file(&f);
    }
    #[test]
    fn retries_use_other_clients() {
        assert_eq!(CLIENT_TRIES[0], None);
        assert!(CLIENT_TRIES[1..].iter().all(|c| c.is_some_and(|c| c.starts_with("youtube:player_client="))));
    }
    #[test]
    fn last_error_is_remembered_for_diagnostics() {
        let e = last_error(b"WARNING: x\nERROR: [youtube] abc: Sign in to confirm you're not a bot", "falhou");
        assert!(bot_blocked(&e) && !e.starts_with("ERROR"));
        assert_eq!(LAST_ERR.lock().unwrap().as_ref().map(|l| l.1.clone()), Some(e)); // same text as the test above: they run in parallel
    }
    #[test]
    fn qjs_asset_matches_this_platform() {
        assert!(QJS_ASSET.starts_with("qjs-"));
        assert_eq!(QJS_ASSET.ends_with(".exe"), cfg!(windows));
    }
}
