//! RizeTune Local (PC): read playlists from other platforms with no account or API key —
//! Spotify (public embed + full list through an off-screen window), Apple Music and Deezer short links.
//! The pages are fetched here because the app's webview can't read other sites (CORS).

use crate::online::guard;
use serde_json::{json, Value};
use std::sync::mpsc;
use std::time::Duration;
use tauri::{AppHandle, Emitter, WebviewUrl, WebviewWindowBuilder};

const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
const PAGES: &[&str] = &[
    "https://open.spotify.com/embed/", "https://music.apple.com/", "https://link.deezer.com/", "https://deezer.page.link/",
    "https://www.deezer.com/", "https://spotify.link/", "https://spotify.app.link/",
];

/// GET a public page of a music platform → { url (after redirects), text }.
#[tauri::command]
pub async fn web_page(url: String) -> Result<Value, String> {
    guard()?;
    if !PAGES.iter().any(|p| url.starts_with(p)) { return Err("site não suportado".into()); }
    tauri::async_runtime::spawn_blocking(move || {
        let r = ureq::AgentBuilder::new().timeout(Duration::from_secs(20)).redirects(8).build()
            .get(&url).set("User-Agent", UA).set("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8").call()
            .map_err(|e| match e { ureq::Error::Status(c, _) => format!("o site respondeu HTTP {c} (playlist privada?)"), e => e.to_string() })?;
        let final_url = r.get_url().to_string();
        let mut text = String::new();
        std::io::Read::read_to_string(&mut r.into_reader().take(16 * 1024 * 1024), &mut text).map_err(|e| e.to_string())?;
        Ok(json!({ "url": final_url, "text": text }))
    }).await.map_err(|e| e.to_string())?
}
use std::io::Read as _;

fn pct_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Ok(v) = u8::from_str_radix(std::str::from_utf8(&b[i + 1..i + 3]).unwrap_or("zz"), 16) { out.push(v); i += 3; continue; }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Whole public Spotify playlist (the embed stops at 100): the real page is opened off-screen, scrolled and read.
#[tauri::command]
pub async fn spotify_playlist(app: AppHandle, id: String) -> Result<String, String> {
    guard()?;
    if id.is_empty() || id.len() > 40 || !id.chars().all(|c| c.is_ascii_alphanumeric()) { return Err("link do Spotify inválido".into()); }
    let label = format!("spotify{}", std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0));
    let (tx, rx) = mpsc::channel::<Result<String, String>>();
    let tx = std::sync::Mutex::new(tx);
    let app2 = app.clone();
    let url = tauri::Url::parse(&format!("https://open.spotify.com/playlist/{id}")).map_err(|e| e.to_string())?;
    let win = WebviewWindowBuilder::new(&app, &label, WebviewUrl::External(url))
        .title("RizeTune — lendo playlist")
        .inner_size(1100.0, 1300.0)
        // logical units: at 150-250 % display scale -30000 overflowed Windows' ±32767 window coordinates and
        // the page showed up on screen; -12000 stays in range at any scale and is still far off every monitor
        .position(-12000.0, -12000.0)
        .decorations(false)
        .skip_taskbar(true)
        .focused(false)
        .user_agent(UA)
        .initialization_script(include_str!("spotify_scrape.js"))
        .on_navigation(move |u| {
            let host = u.host_str().unwrap_or("");
            // stay on the playlist: Spotify sometimes sends logged-out visitors to its Premium ad (www.spotify.com),
            // which used to end the reading half-way
            if host == "open.spotify.com" { return true; }
            if !host.ends_with(".invalid") { return false; }
            let data = pct_decode(u.fragment().unwrap_or(""));
            match host {
                "rm-progress.invalid" => {
                    let (n, t) = data.split_once('/').unwrap_or(("0", "0"));
                    let _ = app2.emit("sp-progress", json!({ "n": n.parse::<u32>().unwrap_or(0), "total": t.parse::<u32>().unwrap_or(0) }));
                }
                "rm-done.invalid" => { let _ = tx.lock().unwrap().send(Ok(data)); }
                _ => { let _ = tx.lock().unwrap().send(Err(data)); }
            }
            false
        })
        .build()
        .map_err(|e| e.to_string())?;
    let _ = win.set_position(tauri::PhysicalPosition::new(-20000, -20000));
    let res = tauri::async_runtime::spawn_blocking(move || rx.recv_timeout(Duration::from_secs(300)))
        .await.map_err(|e| e.to_string())?;
    let _ = win.destroy();
    match res { Ok(r) => r, Err(_) => Err("o Spotify demorou demais para responder".into()) }
}
