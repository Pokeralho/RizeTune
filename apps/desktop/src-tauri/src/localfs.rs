//! Music folders for RizeTune Local on the PC, done natively.
//! WebKitGTK (Linux) has no `showDirectoryPicker`, and reading whole files over IPC is slow everywhere, so:
//!  • `pick_folder` opens the system folder dialog and remembers the choice (folders.json in the app data dir),
//!  • `folder_list` walks a remembered folder (audio + cover images),
//!  • `read_range` returns a slice of a file (tag reading only needs the head/tail),
//!  • `file_url` plays a file straight from disk through the local range-capable proxy (instant start, no RAM copy).
//! Every call is limited to folders the user picked (plus the app's own Music/RizeTune and cache dirs).

use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use tauri::{AppHandle, Manager};

// the last ones (AIFF, WavPack, Monkey's Audio, DSD) and ALAC inside .m4a are decoded natively: decode.rs
const AUDIO: &[&str] = &["mp3", "flac", "m4a", "mp4", "aac", "ogg", "oga", "opus", "wav", "webm", "aif", "aiff", "aifc", "wv", "ape", "dsf", "dff"];
const IMAGE: &[&str] = &["jpg", "jpeg", "png", "webp"];
static LOCK: Mutex<()> = Mutex::new(());

fn store(app: &AppHandle) -> Result<PathBuf, String> {
    let d = app.path().app_data_dir().map_err(|e| e.to_string())?;
    std::fs::create_dir_all(&d).map_err(|e| e.to_string())?;
    Ok(d.join("folders.json"))
}
fn folders(app: &AppHandle) -> Vec<PathBuf> {
    let Ok(f) = store(app) else { return vec![] };
    std::fs::read_to_string(f).ok().and_then(|s| serde_json::from_str::<Vec<String>>(&s).ok()).unwrap_or_default()
        .into_iter().map(PathBuf::from).collect()
}
fn save(app: &AppHandle, list: &[PathBuf]) -> Result<(), String> {
    let v: Vec<String> = list.iter().map(|p| p.to_string_lossy().into_owned()).collect();
    std::fs::write(store(app)?, serde_json::to_string(&v).map_err(|e| e.to_string())?).map_err(|e| e.to_string())
}
/// Inside a folder the user picked, or the app's own folders.
pub(crate) fn allowed(app: &AppHandle, p: &Path) -> bool {
    let Ok(p) = p.canonicalize() else { return false };
    folders(app).iter().filter_map(|d| d.canonicalize().ok()).any(|d| p.starts_with(d)) || crate::online::inside(app, &p)
}
fn ext(p: &Path) -> String { p.extension().and_then(|x| x.to_str()).unwrap_or("").to_ascii_lowercase() }
pub(crate) fn mime_of(p: &Path) -> &'static str {
    match ext(p).as_str() {
        "mp3" => "audio/mpeg", "flac" => "audio/flac", "m4a" | "mp4" | "aac" => "audio/mp4", "ogg" | "oga" | "opus" => "audio/ogg",
        "wav" => "audio/wav", "webm" => "audio/webm", "aif" | "aiff" | "aifc" => "audio/aiff", _ => "application/octet-stream",
    }
}

#[tauri::command]
pub async fn pick_folder(app: AppHandle) -> Result<Option<Value>, String> {
    crate::online::guard()?;
    use tauri_plugin_dialog::DialogExt;
    let picked = tauri::async_runtime::spawn_blocking({
        let app = app.clone();
        move || app.dialog().file().set_title("Escolha uma pasta de músicas").blocking_pick_folder()
    }).await.map_err(|e| e.to_string())?;
    let Some(fp) = picked else { return Ok(None) };
    let dir = fp.into_path().map_err(|e| e.to_string())?.canonicalize().map_err(|e| e.to_string())?;
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut list = folders(&app);
    if !list.iter().any(|d| d == &dir) { list.push(dir.clone()); save(&app, &list)?; }
    let name = dir.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_else(|| dir.to_string_lossy().into_owned());
    Ok(Some(json!({ "path": dir.to_string_lossy(), "name": name })))
}

#[tauri::command]
pub fn folder_forget(app: AppHandle, path: String) -> Result<(), String> {
    crate::online::guard()?;
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let p = PathBuf::from(&path);
    let list: Vec<PathBuf> = folders(&app).into_iter().filter(|d| d != &p).collect();
    save(&app, &list)
}

#[tauri::command]
pub async fn folder_list(app: AppHandle, path: String) -> Result<Value, String> {
    crate::online::guard()?;
    let root = PathBuf::from(&path);
    if !folders(&app).iter().any(|d| d == &root) { return Err("pasta não autorizada — adicione de novo".into()); }
    tauri::async_runtime::spawn_blocking(move || {
        let mut out = vec![];
        let mut stack = vec![(root.clone(), 0usize)];
        while let Some((dir, depth)) = stack.pop() {
            let Ok(rd) = std::fs::read_dir(&dir) else { continue };
            for e in rd.flatten() {
                let p = e.path();
                let name = e.file_name().to_string_lossy().into_owned();
                if name.starts_with('.') { continue; }
                let Ok(ft) = e.file_type() else { continue };
                if ft.is_dir() { if depth < 12 { stack.push((p, depth + 1)); } continue; }
                let x = ext(&p);
                if !AUDIO.contains(&x.as_str()) && !IMAGE.contains(&x.as_str()) { continue; }
                let Ok(m) = e.metadata() else { continue };
                let mtime = m.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as u64).unwrap_or(0);
                let rel = p.strip_prefix(&root).map(|r| r.to_string_lossy().replace('\\', "/")).unwrap_or(name);
                out.push(json!({ "path": rel, "abs": p.to_string_lossy(), "size": m.len(), "mtime": mtime }));
                if out.len() >= 60_000 { return Ok(json!({ "files": out, "truncated": true })); }
            }
        }
        Ok(json!({ "files": out }))
    }).await.map_err(|e| e.to_string())?
}

/// Bytes [start, end) of a file (≤ 8 MB per call) — enough for tags and covers without reading whole songs.
#[tauri::command]
pub fn read_range(app: AppHandle, path: String, start: u64, end: u64) -> Result<tauri::ipc::Response, String> {
    crate::online::guard()?;
    let p = PathBuf::from(&path);
    if !allowed(&app, &p) { return Err("fora das pastas autorizadas".into()); }
    use std::io::{Read, Seek, SeekFrom};
    let mut f = std::fs::File::open(&p).map_err(|e| e.to_string())?;
    let len = end.saturating_sub(start).min(8 * 1024 * 1024);
    f.seek(SeekFrom::Start(start)).map_err(|e| e.to_string())?;
    let mut buf = Vec::with_capacity(len as usize);
    f.take(len).read_to_end(&mut buf).map_err(|e| e.to_string())?;
    Ok(tauri::ipc::Response::new(buf))
}

/// A local http URL that streams the file from disk with byte ranges (seeking works, playback starts at once).
/// Formats the webview can't play (ALAC, AIFF, WavPack, APE, DSD) come out decoded, as a seekable WAV stream.
#[tauri::command]
pub fn file_url(app: AppHandle, path: String) -> Result<String, String> {
    crate::online::guard()?;
    let p = PathBuf::from(&path);
    if !allowed(&app, &p) { return Err("fora das pastas autorizadas".into()); }
    let p = p.canonicalize().map_err(|e| e.to_string())?;
    if crate::decode::kind(&p).is_some() { return crate::stream::publish_decoded(p); }
    crate::stream::publish_file(p.clone(), mime_of(&p))
}
