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
/// The remembered folders, parsed once (every read_range / file_url checks them) and guarded by the same lock
/// that serializes changes to folders.json. `None` until first use.
static FOLDERS: Mutex<Option<Vec<PathBuf>>> = Mutex::new(None);

fn store(app: &AppHandle) -> Result<PathBuf, String> {
    let d = app.path().app_data_dir().map_err(|e| e.to_string())?;
    std::fs::create_dir_all(&d).map_err(|e| e.to_string())?;
    Ok(d.join("folders.json"))
}
fn parse(s: &str) -> Vec<PathBuf> {
    serde_json::from_str::<Vec<String>>(s).unwrap_or_default().into_iter().map(PathBuf::from).collect()
}
/// Run `f` on the folder list under the lock (loaded from disk on first use).
fn with_folders<R>(app: &AppHandle, f: impl FnOnce(&mut Vec<PathBuf>) -> R) -> R {
    let mut g = FOLDERS.lock().unwrap_or_else(|e| e.into_inner());
    let list = g.get_or_insert_with(|| store(app).ok().and_then(|f| std::fs::read_to_string(f).ok()).map(|s| parse(&s)).unwrap_or_default());
    f(list)
}
fn folders(app: &AppHandle) -> Vec<PathBuf> { with_folders(app, |l| l.clone()) }
/// Write `list` next to the real file and rename it over: a crash mid-write never leaves a half-written list
/// (which would silently forget every folder).
fn save_to(file: &Path, list: &[PathBuf]) -> Result<(), String> {
    let v: Vec<String> = list.iter().map(|p| p.to_string_lossy().into_owned()).collect();
    let tmp = file.with_extension("json.part");
    std::fs::write(&tmp, serde_json::to_string(&v).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, file).map_err(|e| { let _ = std::fs::remove_file(&tmp); e.to_string() })
}
/// Change the list: the cache only takes the new list once it is safely on disk.
fn update(app: &AppHandle, f: impl FnOnce(&mut Vec<PathBuf>)) -> Result<(), String> {
    let file = store(app)?;
    with_folders(app, |list| {
        let mut next = list.clone();
        f(&mut next);
        if next == *list { return Ok(()); }
        save_to(&file, &next)?;
        *list = next;
        Ok(())
    })
}
/// Inside a folder the user picked, or the app's own folders.
pub(crate) fn allowed(app: &AppHandle, p: &Path) -> bool {
    let Ok(p) = p.canonicalize() else { return false };
    folders(app).iter().filter_map(|d| d.canonicalize().ok()).any(|d| p.starts_with(d)) || crate::online::inside(app, &p)
}
fn ext(p: &Path) -> String { p.extension().and_then(|x| x.to_str()).unwrap_or("").to_ascii_lowercase() }
/// Only the kinds of file `folder_list` shows can be read back: a picked folder may hold documents too.
fn media(p: &Path) -> bool { let x = ext(p); AUDIO.contains(&x.as_str()) || IMAGE.contains(&x.as_str()) }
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
        move || app.dialog().file().set_title(crate::tr("Escolha uma pasta de músicas", "Choose a music folder")).blocking_pick_folder()
    }).await.map_err(|e| e.to_string())?;
    let Some(fp) = picked else { return Ok(None) };
    let dir = fp.into_path().map_err(|e| e.to_string())?.canonicalize().map_err(|e| e.to_string())?;
    update(&app, |list| if !list.iter().any(|d| d == &dir) { list.push(dir.clone()) })?;
    let name = dir.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_else(|| dir.to_string_lossy().into_owned());
    Ok(Some(json!({ "path": dir.to_string_lossy(), "name": name })))
}

#[tauri::command]
pub fn folder_forget(app: AppHandle, path: String) -> Result<(), String> {
    crate::online::guard()?;
    let p = PathBuf::from(&path);
    update(&app, |list| list.retain(|d| d != &p))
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
                if !media(&p) { continue; }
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
/// Off the main thread: a slow or sleeping disk (network share, USB drive spinning up) must not freeze the window.
#[tauri::command]
pub async fn read_range(app: AppHandle, path: String, start: u64, end: u64) -> Result<tauri::ipc::Response, String> {
    crate::online::guard()?;
    tauri::async_runtime::spawn_blocking(move || {
        let p = PathBuf::from(&path);
        if !media(&p) || !allowed(&app, &p) { return Err("fora das pastas autorizadas".to_string()); }
        use std::io::{Read, Seek, SeekFrom};
        let mut f = std::fs::File::open(&p).map_err(|e| e.to_string())?;
        let len = end.saturating_sub(start).min(8 * 1024 * 1024);
        f.seek(SeekFrom::Start(start)).map_err(|e| e.to_string())?;
        let mut buf = Vec::with_capacity(len as usize);
        f.take(len).read_to_end(&mut buf).map_err(|e| e.to_string())?;
        Ok(tauri::ipc::Response::new(buf))
    }).await.map_err(|e| e.to_string())?
}

/// A local http URL that streams the file from disk with byte ranges (seeking works, playback starts at once).
/// Formats the webview can't play (ALAC, AIFF, WavPack, APE, DSD) come out decoded, as a seekable WAV stream.
/// Off the main thread: probing the format opens and parses the file.
#[tauri::command]
pub async fn file_url(app: AppHandle, path: String) -> Result<String, String> {
    crate::online::guard()?;
    tauri::async_runtime::spawn_blocking(move || {
        let p = PathBuf::from(&path);
        if !media(&p) || !allowed(&app, &p) { return Err("fora das pastas autorizadas".to_string()); }
        let p = p.canonicalize().map_err(|e| e.to_string())?;
        if crate::decode::kind(&p).is_some() { return crate::stream::publish_decoded(p); }
        crate::stream::publish_file(p.clone(), mime_of(&p))
    }).await.map_err(|e| e.to_string())?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_media_files_are_readable() {
        assert!(media(Path::new("/m/a/01 - Song.FLAC")) && media(Path::new("C:\\m\\cover.jpg")) && media(Path::new("x.dsf")));
        assert!(!media(Path::new("/home/u/.ssh/id_rsa")) && !media(Path::new("notes.txt")) && !media(Path::new("folder.json")));
    }

    #[test]
    fn folder_list_is_replaced_whole() {
        let dir = std::env::temp_dir().join(format!("rizetune-folders-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let f = dir.join("folders.json");
        let list = vec![PathBuf::from("/música/ç"), PathBuf::from("D:\\Songs")];
        save_to(&f, &list).unwrap();
        assert_eq!(parse(&std::fs::read_to_string(&f).unwrap()), list);
        assert!(!f.with_extension("json.part").exists(), "the temporary file is renamed over the list");
        save_to(&f, &list[..1]).unwrap();
        assert_eq!(parse(&std::fs::read_to_string(&f).unwrap()), list[..1]);
        assert!(parse("{ half a fi").is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
