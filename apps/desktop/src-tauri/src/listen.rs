//! Hearing the words of a song, for lyrics that no caption can put in place (local/api.js decides when).
//! whisper.cpp runs in a second process of this same program (`--listen <model>`), at the lowest priority: the
//! player never waits for it, and if it dies the music goes on. The model is downloaded only when the user turns this on.
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::Mutex;
use tauri::{AppHandle, Manager};

const FLAG: &str = "--listen";
const MODEL: &str = "ggml-small-q5_1.bin";
const MODEL_SIZE: u64 = 190_085_487;
const MODEL_SHA256: &str = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb";
const RATE: usize = 16_000;
const PIECE: usize = 28 * RATE;
const LONGEST: usize = 15 * 60 * RATE * 2; // bytes: mixes and podcasts are left alone

/// whisper.cpp is built with AVX2 (listen.cmake): older processors would crash, and would take many minutes per song anyway.
fn able() -> bool {
    #[cfg(target_arch = "x86_64")]
    return is_x86_feature_detected!("avx2") && is_x86_feature_detected!("fma") && is_x86_feature_detected!("f16c") && is_x86_feature_detected!("bmi2");
    #[cfg(not(target_arch = "x86_64"))]
    return cfg!(target_arch = "aarch64");
}
fn model_path(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(app.path().app_local_data_dir().map_err(|e| e.to_string())?.join("models").join(MODEL))
}
fn ready(p: &Path) -> bool { std::fs::metadata(p).is_ok_and(|m| m.len() == MODEL_SIZE) }

// ---------------------------------------------------------------- the model
static GETTING: AtomicBool = AtomicBool::new(false);
static GOT: AtomicU64 = AtomicU64::new(0);

#[derive(serde::Serialize)]
pub struct State { able: bool, ready: bool, getting: bool, percent: u64 }
#[tauri::command]
pub fn listen_state(app: AppHandle) -> Result<State, String> {
    crate::online::guard()?;
    Ok(State { able: able(), ready: ready(&model_path(&app)?), getting: GETTING.load(SeqCst), percent: GOT.load(SeqCst) * 100 / MODEL_SIZE })
}
/// Copies `from` to `to`, which only gets its name when size and hash are the expected ones.
fn keep(from: &mut dyn Read, to: &Path, size: u64, sha256: &str, got: &AtomicU64) -> Result<(), String> {
    use sha2::Digest;
    let part = to.with_extension("part");
    let r = (|| {
        std::fs::create_dir_all(to.parent().ok_or("pasta inválida")?).map_err(|e| e.to_string())?;
        let (mut f, mut h, mut buf, mut n) = (std::fs::File::create(&part).map_err(|e| e.to_string())?, sha2::Sha256::new(), vec![0u8; 1 << 16], 0u64);
        loop {
            let k = from.read(&mut buf).map_err(|e| e.to_string())?;
            if k == 0 { break; }
            n += k as u64;
            if n > size { return Err("download inválido".to_string()); }
            f.write_all(&buf[..k]).map_err(|e| e.to_string())?;
            h.update(&buf[..k]);
            got.store(n, SeqCst);
        }
        let hex: String = h.finalize().iter().map(|b| format!("{b:02x}")).collect();
        if n != size || hex != sha256 { return Err("download incompleto".to_string()); }
        drop(f);
        std::fs::rename(&part, to).map_err(|e| e.to_string())
    })();
    if r.is_err() { let _ = std::fs::remove_file(&part); }
    r
}
/// Downloads the model (once). Progress: `listen_state`.
#[tauri::command]
pub async fn listen_get(app: AppHandle) -> Result<(), String> {
    crate::online::guard()?;
    if !able() { return Err("este computador não consegue ouvir as músicas".into()); }
    let path = model_path(&app)?;
    if ready(&path) || GETTING.swap(true, SeqCst) { return Ok(()); }
    GOT.store(0, SeqCst);
    let r = tauri::async_runtime::spawn_blocking(move || {
        let r = crate::online::http().get(&format!("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/{MODEL}")).call().map_err(|e| e.to_string())?;
        keep(&mut r.into_reader(), &path, MODEL_SIZE, MODEL_SHA256, &GOT)
    }).await.map_err(|e| e.to_string()).and_then(|r| r);
    GETTING.store(false, SeqCst);
    r
}
/// The user turned it off: gives the space back.
#[tauri::command]
pub fn listen_drop(app: AppHandle) -> Result<(), String> {
    crate::online::guard()?;
    listen_stop();
    match std::fs::remove_file(model_path(&app)?) { Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.to_string()), _ => Ok(()) }
}

// ---------------------------------------------------------------- listening
static ONE: Mutex<()> = Mutex::new(()); // one song at a time
static CHILD: Mutex<Option<Child>> = Mutex::new(None);

/// The words of a song and when each one starts (ms). The body is its sound: 16 kHz, mono, 16-bit.
#[tauri::command]
pub async fn listen_song(app: AppHandle, request: tauri::ipc::Request<'_>) -> Result<Vec<(i64, String)>, String> {
    crate::online::guard()?;
    let pcm: Vec<u8> = match request.body() {
        tauri::ipc::InvokeBody::Raw(b) => b.clone(),
        tauri::ipc::InvokeBody::Json(v) => serde_json::from_value(v.clone()).map_err(|_| "som inválido")?, // a webview without binary messages
    };
    let model = model_path(&app)?;
    if !able() || !ready(&model) { return Err("sem modelo".into()); }
    if pcm.len() < RATE * 2 || pcm.len() > LONGEST { return Err("duração inválida".into()); }
    tauri::async_runtime::spawn_blocking(move || {
        let _one = ONE.lock().unwrap_or_else(|e| e.into_inner());
        let mut c = Command::new(std::env::current_exe().map_err(|e| e.to_string())?);
        c.arg(FLAG).arg(&model);
        words_from(&mut c, &pcm)
    }).await.map_err(|e| e.to_string())?
}
/// Another song plays now: the one being heard doesn't matter any more.
#[tauri::command]
pub fn listen_stop() {
    if let Some(c) = CHILD.lock().unwrap_or_else(|e| e.into_inner()).as_mut() { let _ = c.kill(); }
}
fn words_from(c: &mut Command, pcm: &[u8]) -> Result<Vec<(i64, String)>, String> {
    #[cfg(windows)]
    { use std::os::windows::process::CommandExt; c.creation_flags(0x0800_0000 | 0x0000_0040); } // no window, idle priority: people play games with music on
    let mut child = c.stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null()).spawn().map_err(|e| e.to_string())?;
    let (mut to, mut from) = (child.stdin.take().ok_or("sem entrada")?, child.stdout.take().ok_or("sem saída")?);
    *CHILD.lock().unwrap_or_else(|e| e.into_inner()) = Some(child);
    let mut out = vec![];
    // `to` stays open until the answer is here: when it closes early (the player quit), the other side stops
    let r = to.write_all(&(pcm.len() as u64).to_le_bytes()).and_then(|_| to.write_all(pcm)).and_then(|_| to.flush()).and_then(|_| from.read_to_end(&mut out));
    let done = CHILD.lock().unwrap_or_else(|e| e.into_inner()).take().map(|mut c| { if r.is_err() { let _ = c.kill(); } c.wait() });
    drop(to);
    r.map_err(|e| e.to_string())?;
    if !done.is_some_and(|s| s.is_ok_and(|s| s.success())) { return Err("parou de ouvir".into()); }
    Ok(read_words(&String::from_utf8_lossy(&out)))
}
/// One word per line: `<ms>\t<word>`.
fn read_words(s: &str) -> Vec<(i64, String)> {
    s.lines().filter_map(|l| { let (t, w) = l.split_once('\t')?; let w = w.trim(); Some((t.parse().ok()?, w.to_string())).filter(|_| !w.is_empty()) }).collect()
}

// ---------------------------------------------------------------- the second process
/// `Some(exit code)` when this process was started to listen (it must not open the player).
pub fn child() -> Option<i32> {
    let mut a = std::env::args_os().skip(1);
    if a.next()? != FLAG { return None; }
    let model = a.next()?;
    Some(match hear(Path::new(&model)) { Ok(()) => 0, Err(_) => 1 })
}
fn hear(model: &Path) -> Result<(), String> {
    use whisper_rs::{FullParams, SamplingStrategy, WhisperContext, WhisperContextParameters};
    if !able() { return Err("cpu".into()); }
    #[cfg(unix)]
    let _ = Command::new("renice").args(["-n", "19", "-p", &std::process::id().to_string()]).stdout(Stdio::null()).stderr(Stdio::null()).status();
    let mut inp = std::io::stdin();
    let mut n = [0u8; 8];
    inp.read_exact(&mut n).map_err(|e| e.to_string())?;
    let n = u64::from_le_bytes(n) as usize;
    if n > LONGEST { return Err("tamanho".into()); }
    let mut pcm = vec![0u8; n];
    inp.read_exact(&mut pcm).map_err(|e| e.to_string())?;
    std::thread::spawn(move || { let _ = inp.read(&mut [0u8; 1]); std::process::exit(2) }); // the player is gone
    let pcm: Vec<f32> = pcm.chunks_exact(2).map(|c| i16::from_le_bytes([c[0], c[1]]) as f32 / 32768.0).collect();
    let ctx = WhisperContext::new_with_params(model, WhisperContextParameters::default()).map_err(|e| e.to_string())?;
    let mut st = ctx.create_state().map_err(|e| e.to_string())?;
    let threads = std::thread::available_parallelism().map_or(4, |n| n.get() / 2).clamp(2, 4); // more would be felt by whatever else is open
    // the language once, from the middle (songs start with no voice): asked for every piece it would take twice as long
    let mid = &pcm[(pcm.len() / 2).saturating_sub(PIECE / 2)..];
    st.pcm_to_mel(&mid[..mid.len().min(PIECE)], threads).map_err(|e| e.to_string())?;
    let lang = st.lang_detect(0, threads).ok().and_then(|(id, _)| whisper_rs::get_lang_str(id)).unwrap_or("auto");
    let mut s = String::new();
    // piece by piece: heard in one go, a long instrumental or a repeated chorus makes it lose the rest of the song
    for (i, piece) in pcm.chunks(PIECE).enumerate().filter(|(_, x)| x.len() >= RATE) {
        let mut p = FullParams::new(SamplingStrategy::Greedy { best_of: 1 });
        p.set_n_threads(threads as i32);
        p.set_language(Some(lang));
        p.set_token_timestamps(true); // a word at a time
        p.set_max_len(1);
        p.set_split_on_word(true);
        p.set_no_context(true);
        p.set_temperature_inc(0.0);
        p.set_print_progress(false);
        p.set_print_realtime(false);
        p.set_print_special(false);
        p.set_print_timestamps(false);
        st.full(p, piece).map_err(|e| e.to_string())?;
        let from = (i * PIECE * 1000 / RATE) as i64;
        for w in st.as_iter() {
            let t = w.to_str_lossy().map_err(|e| e.to_string())?;
            s += &format!("{}\t{}\n", from + w.start_timestamp() * 10, t.replace(['\t', '\n', '\r'], " ").trim());
        }
    }
    let mut out = std::io::stdout();
    out.write_all(s.as_bytes()).and_then(|_| out.flush()).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn words_are_read_a_line_at_a_time() {
        assert_eq!(read_words("120\tOlá\n\n400\t \nx\tnada\n950\tmundo novo\n"), [(120, "Olá".to_string()), (950, "mundo novo".to_string())]);
        assert!(read_words("").is_empty());
    }
    #[test]
    fn a_model_is_kept_only_when_whole() {
        let dir = std::env::temp_dir().join(format!("rt-listen-{}", std::process::id()));
        let (to, got) = (dir.join("m.bin"), AtomicU64::new(0));
        let sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"; // "abc"
        assert!(keep(&mut &b"ab"[..], &to, 3, sha, &got).is_err()); // cut short
        assert!(keep(&mut &b"abd"[..], &to, 3, sha, &got).is_err()); // another file
        assert!(keep(&mut &b"abcd"[..], &to, 3, sha, &got).is_err()); // too long
        assert!(!to.exists() && !to.with_extension("part").exists());
        keep(&mut &b"abc"[..], &to, 3, sha, &got).unwrap();
        assert_eq!((std::fs::read(&to).unwrap(), got.load(SeqCst)), (b"abc".to_vec(), 3));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
