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

fn dir(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(app.path().app_local_data_dir().map_err(|e| e.to_string())?.join("ytlogin"))
}
/// The saved session, if the user signed in.
pub(crate) fn cookie_file(app: &AppHandle) -> Option<PathBuf> {
    let f = dir(app).ok()?.join("cookies.txt");
    f.exists().then_some(f)
}

/// A private copy of the session for one yt-dlp run (several run at once and yt-dlp rewrites its cookie file on exit).
/// `save()` after a good run keeps the cookies YouTube refreshed; otherwise the copy is just deleted.
pub(crate) struct Session { tmp: PathBuf, live: PathBuf }
impl Session {
    pub(crate) fn path(&self) -> String { self.tmp.to_string_lossy().into_owned() }
    pub(crate) fn save(&self) {
        if self.live.exists() { let _ = std::fs::rename(&self.tmp, &self.live); } // signed out meanwhile: don't bring it back
    }
}
impl Drop for Session { fn drop(&mut self) { let _ = std::fs::remove_file(&self.tmp); } }
pub(crate) fn session(app: &AppHandle) -> Option<Session> {
    static N: AtomicU64 = AtomicU64::new(0);
    let live = cookie_file(app)?;
    let tmp = live.with_file_name(format!("run-{}-{}.txt", std::process::id(), N.fetch_add(1, Ordering::Relaxed)));
    std::fs::copy(&live, &tmp).ok()?;
    Some(Session { tmp, live })
}

fn is_ours(domain: &str) -> bool {
    let d = domain.trim_start_matches('.');
    d == "youtube.com" || d.ends_with(".youtube.com") || d == "google.com" || d.ends_with(".google.com")
}
/// One cookie as a line of the Netscape cookies.txt that yt-dlp reads.
pub(crate) fn netscape_line(domain: &str, path: &str, secure: bool, expires: Option<i64>, name: &str, value: &str, now: i64) -> String {
    let sub = if domain.starts_with('.') { "TRUE" } else { "FALSE" };
    let exp = expires.filter(|e| *e > 0).unwrap_or(now + 180 * 86_400); // session cookies: keep them for yt-dlp
    format!("{domain}\t{sub}\t{}\t{}\t{exp}\t{name}\t{value}", if path.is_empty() { "/" } else { path }, if secure { "TRUE" } else { "FALSE" })
}
/// YouTube shows the account only with these: the sign-in really finished.
pub(crate) fn signed_in(names: &[(String, String)]) -> bool {
    names.iter().any(|(d, n)| d.trim_start_matches('.').ends_with("youtube.com") && (n == "SAPISID" || n == "__Secure-3PAPISID" || n == "LOGIN_INFO"))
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
/// account is there, save them and close the window.
fn try_capture(win: tauri::WebviewWindow) {
    std::thread::spawn(move || {
        let Ok(all) = win.cookies() else { return };
        let ours: Vec<_> = all.into_iter().filter(|c| c.domain().is_some_and(is_ours)).collect();
        let names: Vec<(String, String)> = ours.iter().map(|c| (c.domain().unwrap_or("").to_string(), c.name().to_string())).collect();
        if !signed_in(&names) { return; }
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
        .title("Entrar no YouTube — RizeTune")
        .inner_size(500.0, 720.0)
        .min_inner_size(380.0, 520.0)
        .center()
        .data_directory(d.join("web"))
        .on_page_load(|w, p| {
            let host = p.url().host_str().unwrap_or("");
            if matches!(p.event(), tauri::webview::PageLoadEvent::Finished) && (host == "www.youtube.com" || host == "m.youtube.com") {
                if let Some(win) = w.app_handle().get_webview_window(LABEL) { try_capture(win); }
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

#[tauri::command]
pub async fn yt_login_status(app: AppHandle) -> Result<Value, String> {
    guard()?;
    let f = cookie_file(&app);
    let since = f.as_ref().and_then(|f| std::fs::metadata(f).ok()).and_then(|m| m.created().or_else(|_| m.modified()).ok())
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs());
    Ok(json!({ "loggedIn": f.is_some(), "since": since }))
}

/// Forget the session: the cookie file now, the login window's profile on its next opening (WebView2 may hold it open).
#[tauri::command]
pub async fn yt_logout(app: AppHandle) -> Result<(), String> {
    guard()?;
    if let Some(w) = app.get_webview_window(LABEL) { let _ = w.destroy(); }
    let d = dir(&app)?;
    let _ = std::fs::remove_file(d.join("cookies.txt"));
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
        assert!(signed_in(&[s(".youtube.com", "SAPISID")]));
        assert!(signed_in(&[s(".youtube.com", "LOGIN_INFO")]));
    }
}
