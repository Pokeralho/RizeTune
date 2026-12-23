//! "Entrar no YouTube" (RizeTune Local for PC). When YouTube blocks a network ("Sign in to confirm you're not a bot"),
//! yt-dlp gets through with the user's own YouTube session. The user signs in on Google's own page, in a separate
//! window with its own browser profile and no access to the app's commands (capabilities only cover "main"). The app
//! never sees the password: once YouTube shows the account, it keeps only the youtube.com / google.com cookies, in a
//! file in its own data folder, for yt-dlp's --cookies. "Sair" deletes that file and the window's profile.

use crate::online::guard;
use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder, WindowEvent};

const LABEL: &str = "yt-login";
const START: &str = "https://accounts.google.com/ServiceLogin?service=youtube&hl=pt-BR&continue=https%3A%2F%2Fwww.youtube.com%2F";
const QUIET: &str = "https://www.youtube.com/robots.txt";

fn dir(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(app.path().app_local_data_dir().map_err(|e| e.to_string())?.join("ytlogin"))
}
/// The saved session, if the user signed in and YouTube still takes it.
pub(crate) fn cookie_file(app: &AppHandle) -> Option<PathBuf> {
    let d = dir(app).ok()?;
    let f = d.join("cookies.txt");
    (f.exists() && !d.join("ended").exists()).then_some(f)
}
/// yt-dlp's warning when YouTube answers a signed-in request by clearing the login: that session is over, for good.
pub(crate) fn session_ended(stderr: &[u8]) -> bool { String::from_utf8_lossy(stderr).contains("cookies are no longer valid") }

/// A private copy of the session for one yt-dlp run (several run at once and yt-dlp rewrites its cookie file on exit).
/// `save()` after a good run keeps the cookies YouTube refreshed; otherwise the copy is just deleted.
pub(crate) struct Session { tmp: PathBuf, live: PathBuf, from: Vec<u8> }
static SAVING: std::sync::Mutex<()> = std::sync::Mutex::new(());
impl Session {
    pub(crate) fn path(&self) -> String { self.tmp.to_string_lossy().into_owned() }
    /// Only over the file this copy came from: signed out meanwhile, it must not come back; refreshed by another run (or
    /// signed in again), older cookies must not replace the newer ones.
    pub(crate) fn save(&self) {
        let _one = SAVING.lock().unwrap_or_else(|e| e.into_inner());
        if std::fs::read(&self.live).is_ok_and(|b| b == self.from) { let _ = std::fs::rename(&self.tmp, &self.live); }
    }
    /// YouTube ended this session: stop using it, and let the next sign-in start on a clean page.
    pub(crate) fn ended(&self) {
        let _one = SAVING.lock().unwrap_or_else(|e| e.into_inner());
        if std::fs::read(&self.live).is_ok_and(|b| b == self.from) { for f in ["ended", "reset"] { let _ = std::fs::write(self.live.with_file_name(f), ""); } }
    }
}
impl Drop for Session { fn drop(&mut self) { let _ = std::fs::remove_file(&self.tmp); } }
pub(crate) fn session(app: &AppHandle) -> Option<Session> {
    static N: AtomicU64 = AtomicU64::new(0);
    let live = cookie_file(app)?;
    let tmp = live.with_file_name(format!("run-{}-{}.txt", std::process::id(), N.fetch_add(1, Ordering::Relaxed)));
    let from = std::fs::read(&live).ok()?;
    write_private(&tmp, dotted(&String::from_utf8_lossy(&from)).as_bytes()).ok()?;
    Some(Session { tmp, live, from })
}

fn is_ours(domain: &str) -> bool {
    let d = domain.trim_start_matches('.');
    d == "youtube.com" || d.ends_with(".youtube.com") || d == "google.com" || d.ends_with(".google.com")
}
/// The webview hands over ".youtube.com" as "youtube.com". Kept like that, yt-dlp files YouTube's refreshed cookies (and
/// the one that says the session is over) as different ones, and goes on sending the old values next to them.
fn site(domain: &str) -> String {
    if domain == "youtube.com" || domain == "google.com" { format!(".{domain}") } else { domain.to_string() }
}
/// Repair a session saved by 0.1.5 or older: one line per cookie, the refreshed one (already ".youtube.com") winning.
fn dotted(text: &str) -> String {
    let id = |l: &str| { let f: Vec<&str> = l.split('\t').collect(); (f.len() == 7).then(|| (site(f[0]), f[2].to_string(), f[5].to_string())) };
    let fresh: std::collections::HashSet<_> = text.lines().filter(|l| l.starts_with('.')).filter_map(id).collect();
    let mut out = String::new();
    for l in text.lines() {
        match l.split_once('\t') {
            Some((d, rest)) if site(d) != d => {
                if id(l).is_some_and(|k| fresh.contains(&k)) { continue; }
                out.push_str(&format!("{}\tTRUE\t{}\n", site(d), rest.split_once('\t').map_or("", |x| x.1)));
            }
            _ => { out.push_str(l); out.push('\n'); }
        }
    }
    out
}
/// One cookie as a line of the Netscape cookies.txt that yt-dlp reads.
pub(crate) fn netscape_line(domain: &str, path: &str, secure: bool, expires: Option<i64>, name: &str, value: &str, now: i64) -> String {
    let domain = site(domain);
    let sub = if domain.starts_with('.') { "TRUE" } else { "FALSE" };
    let exp = expires.filter(|e| *e > 0).unwrap_or(now + 180 * 86_400); // session cookies: keep them for yt-dlp
    format!("{domain}\t{sub}\t{}\t{}\t{exp}\t{name}\t{value}", if path.is_empty() { "/" } else { path }, if secure { "TRUE" } else { "FALSE" })
}
/// The sign-in really finished: yt-dlp needs both of these to use the account.
pub(crate) fn signed_in(names: &[(String, String)]) -> bool {
    let has = |want: &[&str]| names.iter().any(|(d, n)| d.trim_start_matches('.').ends_with("youtube.com") && want.contains(&n.as_str()));
    has(&["LOGIN_INFO"]) && has(&["SAPISID", "__Secure-3PAPISID"])
}

/// The session is a login: on Linux / macOS only the user may read it (0600; the per-run copies keep the mode,
/// fs::copy carries it over). Windows already keeps the app data folder private to the user.
fn write_private(path: &std::path::Path, data: &[u8]) -> std::io::Result<()> {
    use std::io::Write;
    let _ = std::fs::remove_file(path); // a leftover would keep its old mode
    let mut o = std::fs::OpenOptions::new();
    o.write(true).create_new(true);
    #[cfg(unix)]
    { use std::os::unix::fs::OpenOptionsExt; o.mode(0o600); }
    o.open(path)?.write_all(data)
}

/// Read the login window's cookies (on its own thread: WebView2 deadlocks if asked from an event handler) and, once the
/// account is there, save them and close the window. An open YouTube page keeps renewing the session, which would end the
/// copy taken from it: so the window first goes to a page of YouTube's that runs nothing (`quiet`), as yt-dlp advises.
fn try_capture(win: tauri::WebviewWindow, quiet: bool) {
    std::thread::spawn(move || {
        let Ok(all) = win.cookies() else { return };
        let ours: Vec<_> = all.into_iter().filter(|c| c.domain().is_some_and(is_ours)).collect();
        let names: Vec<(String, String)> = ours.iter().map(|c| (c.domain().unwrap_or("").to_string(), c.name().to_string())).collect();
        if !signed_in(&names) { return; }
        if !quiet { if let Ok(u) = tauri::Url::parse(QUIET) { let _ = win.navigate(u); } return; }
        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0);
        let mut text = String::from("# Netscape HTTP Cookie File\n# RizeTune: sessão do YouTube para o yt-dlp. Não compartilhe este arquivo.\n");
        for c in &ours {
            let exp = c.expires_datetime().map(|t| t.unix_timestamp());
            text.push_str(&netscape_line(c.domain().unwrap_or(""), c.path().unwrap_or("/"), c.secure().unwrap_or(false), exp, c.name(), c.value(), now));
            text.push('\n');
        }
        let app = win.app_handle().clone();
        let Ok(d) = dir(&app) else { return };
        let _ = std::fs::create_dir_all(&d);
        let tmp = d.join("cookies.part");
        if write_private(&tmp, text.as_bytes()).is_ok() && std::fs::rename(&tmp, d.join("cookies.txt")).is_ok() {
            let _ = std::fs::remove_file(d.join("ended"));
            let _ = app.emit("yt-login", json!({ "ok": true }));
            let _ = win.close();
        }
    });
}

/// Open Google's sign-in page for YouTube in its own window. The result arrives as the "yt-login" event { ok }.
#[tauri::command]
pub async fn yt_login_open(app: AppHandle) -> Result<(), String> {
    guard()?;
    if let Some(w) = app.get_webview_window(LABEL) { let _ = w.unminimize(); let _ = w.set_focus(); return Ok(()); }
    let d = dir(&app)?;
    if d.join("reset").exists() { let _ = std::fs::remove_dir_all(d.join("web")); let _ = std::fs::remove_file(d.join("reset")); }
    std::fs::create_dir_all(&d).map_err(|e| e.to_string())?;
    let url = tauri::Url::parse(START).map_err(|e| e.to_string())?;
    let win = WebviewWindowBuilder::new(&app, LABEL, WebviewUrl::External(url))
        .title(crate::tr("Entrar com o Google — RizeTune", "Sign in with Google — RizeTune"))
        .inner_size(500.0, 720.0)
        .min_inner_size(380.0, 520.0)
        .center()
        .data_directory(d.join("web"))
        .on_page_load(|w, p| {
            let host = p.url().host_str().unwrap_or("");
            if matches!(p.event(), tauri::webview::PageLoadEvent::Finished) && (host == "www.youtube.com" || host == "m.youtube.com") {
                if let Some(win) = w.app_handle().get_webview_window(LABEL) { try_capture(win, p.url().path() == "/robots.txt"); }
            }
        })
        .build()
        .map_err(|e| e.to_string())?;
    let app2 = app.clone();
    win.on_window_event(move |e| {
        if let WindowEvent::Destroyed = e { let _ = app2.emit("yt-login", json!({ "ok": cookie_file(&app2).is_some(), "closed": true })); }
    });
    Ok(())
}

/// There was an account, and YouTube ended its session.
pub(crate) fn ended(app: &AppHandle) -> bool { dir(app).is_ok_and(|d| d.join("ended").exists()) }

#[tauri::command]
pub async fn yt_login_status(app: AppHandle) -> Result<Value, String> {
    guard()?;
    let f = cookie_file(&app);
    let since = f.as_ref().and_then(|f| std::fs::metadata(f).ok()).and_then(|m| m.created().or_else(|_| m.modified()).ok())
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs());
    Ok(json!({ "loggedIn": f.is_some(), "since": since, "ended": ended(&app) }))
}

/// Forget the session: the cookie file now, the login window's profile on its next opening (WebView2 may hold it open).
#[tauri::command]
pub async fn yt_logout(app: AppHandle) -> Result<(), String> {
    guard()?;
    if let Some(w) = app.get_webview_window(LABEL) { let _ = w.destroy(); }
    let d = dir(&app)?;
    for f in ["cookies.txt", "ended"] { let _ = std::fs::remove_file(d.join(f)); }
    if let Ok(rd) = std::fs::read_dir(&d) {
        for p in rd.flatten().map(|e| e.path()) { if p.file_name().is_some_and(|n| n.to_string_lossy().starts_with("run-")) { let _ = std::fs::remove_file(p); } }
    }
    if std::fs::remove_dir_all(d.join("web")).is_err() && d.join("web").exists() { let _ = std::fs::write(d.join("reset"), ""); }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn cookie_lines_are_netscape() {
        assert_eq!(netscape_line(".youtube.com", "/", true, Some(1_900_000_000), "SAPISID", "abc", 0), ".youtube.com\tTRUE\t/\tTRUE\t1900000000\tSAPISID\tabc");
        assert_eq!(netscape_line("accounts.google.com", "", false, None, "x", "y", 100), "accounts.google.com\tFALSE\t/\tFALSE\t15552100\tx\ty");
    }
    #[test]
    fn session_file_is_private() {
        let p = std::env::temp_dir().join(format!("rizetune-cookies-{}.part", std::process::id()));
        std::fs::write(&p, "old").unwrap();
        write_private(&p, b"# Netscape HTTP Cookie File\n").unwrap();
        assert_eq!(std::fs::read(&p).unwrap(), b"# Netscape HTTP Cookie File\n");
        #[cfg(unix)]
        { use std::os::unix::fs::PermissionsExt; assert_eq!(std::fs::metadata(&p).unwrap().permissions().mode() & 0o777, 0o600); }
        let _ = std::fs::remove_file(&p);
    }
    #[test]
    fn only_youtube_and_google_cookies_are_kept() {
        assert!(is_ours(".youtube.com") && is_ours("accounts.google.com") && is_ours(".google.com"));
        assert!(!is_ours(".evilyoutube.com") && !is_ours("google.com.evil.net") && !is_ours(".doubleclick.net"));
    }
    #[test]
    fn signed_in_needs_the_account_cookie() {
        let s = |d: &str, n: &str| (d.to_string(), n.to_string());
        assert!(!signed_in(&[s(".youtube.com", "VISITOR_INFO1_LIVE"), s(".google.com", "SAPISID")]));
        assert!(!signed_in(&[s("youtube.com", "SAPISID")]), "without LOGIN_INFO yt-dlp would go anonymous");
        assert!(signed_in(&[s("youtube.com", "SAPISID"), s("youtube.com", "LOGIN_INFO")]));
        assert!(signed_in(&[s(".youtube.com", "__Secure-3PAPISID"), s(".youtube.com", "LOGIN_INFO")]));
    }
    #[test]
    fn site_cookies_keep_their_dot() {
        // the webview drops it; without it YouTube's refreshed cookies pile up next to the old ones
        assert_eq!(netscape_line("youtube.com", "/", true, Some(1_900_000_000), "LOGIN_INFO", "a", 0), ".youtube.com\tTRUE\t/\tTRUE\t1900000000\tLOGIN_INFO\ta");
        assert!(netscape_line("accounts.google.com", "/", true, None, "__Host-GAPS", "a", 0).starts_with("accounts.google.com\tFALSE\t"));
    }
    #[test]
    fn an_old_session_file_is_repaired() {
        let old = "# Netscape HTTP Cookie File\nyoutube.com\tFALSE\t/\tTRUE\t9\tLOGIN_INFO\ta\nyoutube.com\tFALSE\t/\tTRUE\t9\t__Secure-3PSIDCC\told\naccounts.google.com\tFALSE\t/\tTRUE\t9\tLSID\tb\n.youtube.com\tTRUE\t/\tTRUE\t9\t__Secure-3PSIDCC\tnew\n";
        let new = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t9\tLOGIN_INFO\ta\naccounts.google.com\tFALSE\t/\tTRUE\t9\tLSID\tb\n.youtube.com\tTRUE\t/\tTRUE\t9\t__Secure-3PSIDCC\tnew\n";
        assert_eq!(dotted(old), new);
        assert_eq!(dotted(new), new);
    }
    #[test]
    fn a_session_is_only_replaced_by_its_own_copy() {
        let d = std::env::temp_dir().join(format!("rizetune-session-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        let live = d.join("cookies.txt");
        let copy = |n: &str, text: &str| { let tmp = d.join(n); std::fs::write(&tmp, text).unwrap(); Session { tmp, live: live.clone(), from: std::fs::read(&live).unwrap() } };
        std::fs::write(&live, "one").unwrap();
        let (a, b) = (copy("a", "two"), copy("b", "late"));
        a.save(); b.save();
        assert_eq!(std::fs::read_to_string(&live).unwrap(), "two");
        b.ended(); // a run that began with the older cookies says nothing about the new ones
        assert!(!d.join("ended").exists());
        copy("c", "x").ended();
        assert!(d.join("ended").exists() && d.join("reset").exists());
        let _ = std::fs::remove_dir_all(&d);
    }
    #[test]
    fn an_ended_session_is_recognised() {
        assert!(session_ended(b"WARNING: [youtube] The provided YouTube account cookies are no longer valid. They have likely been rotated"));
        assert!(!session_ended(b"ERROR: [youtube] abc: Sign in to confirm you're not a bot"));
    }
}
