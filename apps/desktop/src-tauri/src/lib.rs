mod decode;
mod discord;
mod imports;
mod listen;
mod localfs;
mod mixer;
mod online;
mod ytlogin;
mod stream;

use tauri::{
    menu::{Menu, MenuItem, PredefinedMenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    Manager, WebviewWindow, WindowEvent,
};

/// Run a shell action of the web app (same buttons the UI uses), e.g. toggle / next / mini.
fn act(win: &WebviewWindow, action: &str) {
    let _ = win.eval(&format!(
        "document.querySelector('[data-act=\"{action}\"]')?.click()"
    ));
}

fn show(win: &WebviewWindow) {
    let _ = win.show();
    let _ = win.unminimize();
    let _ = win.set_focus();
}

/// Overlay mini player: whole-window opacity (Win32 layered window). 1.0 turns it back into a normal window.
#[tauri::command]
fn set_opacity(window: WebviewWindow, alpha: f64) {
    #[cfg(windows)]
    unsafe {
        use windows::Win32::Foundation::{COLORREF, HWND};
        use windows::Win32::UI::WindowsAndMessaging::*;
        let Ok(h) = window.hwnd() else { return };
        let hwnd = HWND(h.0 as _);
        let ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
        let a = (alpha.clamp(0.15, 1.0) * 255.0).round() as u8;
        if a == 255 {
            SetWindowLongPtrW(hwnd, GWL_EXSTYLE, ex & !(WS_EX_LAYERED.0 as isize));
        } else {
            SetWindowLongPtrW(hwnd, GWL_EXSTYLE, ex | WS_EX_LAYERED.0 as isize);
            let _ = SetLayeredWindowAttributes(hwnd, COLORREF(0), a, LWA_ALPHA);
        }
    }
    #[cfg(not(windows))]
    { let _ = (window, alpha); }
}

// ---------------------------------------------------------------- language of the native texts (tray, window titles, dialogs)
static ENGLISH: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// The page keeps the choice (`rt_lang`) and tells it on every load; until then the texts are in Portuguese.
pub(crate) fn tr(pt: &'static str, en: &'static str) -> &'static str {
    if ENGLISH.load(std::sync::atomic::Ordering::Relaxed) { en } else { pt }
}

/// The tray's items: id, Portuguese, English.
const TRAY: [(&str, &str, &str); 7] = [
    ("toggle", "Tocar / Pausar", "Play / Pause"),
    ("prev", "Anterior", "Previous"),
    ("next", "Próxima", "Next"),
    ("mini", "Mini Player", "Mini Player"),
    ("show", "Abrir janela", "Open window"),
    ("server", "Trocar servidor…", "Change server…"),
    ("quit", "Sair (parar a música)", "Quit (stop the music)"),
];
const APP_NAME: &str = if option_env!("RM_LOCAL").is_some() { "RizeTune Local" } else { "RizeTune" };
fn tray_tip() -> String { format!("{APP_NAME} — {}", tr("tocando em segundo plano; clique para abrir", "playing in the background; click to open")) }

struct TrayItems(Vec<MenuItem<tauri::Wry>>);

#[tauri::command]
fn set_lang(app: tauri::AppHandle, lang: String) {
    ENGLISH.store(lang == "en", std::sync::atomic::Ordering::Relaxed);
    if let Some(items) = app.try_state::<TrayItems>() {
        for it in &items.0 {
            if let Some((_, pt, en)) = TRAY.iter().find(|t| it.id().as_ref() == t.0) { let _ = it.set_text(tr(pt, en)); }
        }
    }
    if let Some(t) = app.tray_by_id("main") { let _ = t.set_tooltip(Some(tray_tip())); }
}

// ---------------------------------------------------------------- auto-update (signed packages from GitHub Releases)
#[derive(Default)]
struct PendingUpdate(std::sync::Mutex<Option<(tauri_plugin_updater::Update, Vec<u8>)>>);

impl PendingUpdate {
    fn version(&self) -> Option<String> { self.0.lock().unwrap_or_else(|e| e.into_inner()).as_ref().map(|(u, _)| u.version.clone()) }
}

/// Show the "update ready" banner in the page. Also called on every page load while an update waits: the first
/// try can land while the page is still loading or navigating (the server page, a server switch) and be lost.
fn offer_update(w: &tauri::Webview, v: &str) {
    // the version comes from the signed manifest, but it is still text going into a script
    let v: String = v.chars().filter(|c| c.is_ascii_alphanumeric() || ".-+".contains(*c)).take(32).collect();
    let (ready, now, later) = (tr("Versão {v} pronta", "Version {v} is ready").replace("{v}", &v), tr("Atualizar agora", "Update now"), tr("Depois", "Later"));
    let _ = w.eval(format!(r#"(() => {{
  const show = () => {{
  if (document.getElementById('rmUpd') || !document.body) return;
  const b = document.createElement('div'); b.id = 'rmUpd';
  b.style.cssText = 'position:fixed;left:50%;bottom:110px;transform:translateX(-50%);z-index:9999;display:flex;gap:12px;align-items:center;padding:10px 12px 10px 16px;background:var(--sheet,#131111);border:1.5px solid var(--ink,#ece4d8);color:var(--ink,#ece4d8);font:600 13px var(--font-body,system-ui);box-shadow:4px 4px 0 var(--kakugan-deep,#5c0915)';
  b.innerHTML = '<span><i style="display:inline-block;width:3px;height:12px;margin-right:8px;background:var(--kakugan,#e0142f);vertical-align:-1px"></i>{ready}</span><button style="background:var(--kakugan-btn,#b8102a);color:var(--on-kakugan,#f4ede2);border:0;padding:8px 14px;font:700 12px var(--font-tech,system-ui);letter-spacing:.08em;text-transform:uppercase;cursor:pointer">{now}</button><button style="background:none;border:0;color:var(--ink-2,#a69e93);cursor:pointer;font:600 12px var(--font-body,system-ui)">{later}</button>';
  b.children[1].onclick = () => window.__TAURI__.core.invoke('apply_update');
  b.children[2].onclick = () => b.remove();
  document.body.append(b);
  }};
  if (document.body) show(); else addEventListener('DOMContentLoaded', show, {{ once: true }});
}})()"#));
}

fn watch_updates(app: tauri::AppHandle) {
    use tauri_plugin_updater::UpdaterExt;
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_secs(20)).await; // let the app settle first
        loop {
            if let Ok(up) = app.updater() {
                if let Ok(Some(u)) = up.check().await {
                    if let Ok(bytes) = u.download(|_, _| {}, || {}).await {
                        let v = u.version.clone();
                        *app.state::<PendingUpdate>().0.lock().unwrap_or_else(|e| e.into_inner()) = Some((u, bytes));
                        if let Some(w) = app.get_webview_window("main") { offer_update(w.as_ref(), &v); }
                        return;
                    }
                }
            }
            tokio::time::sleep(std::time::Duration::from_secs(6 * 3600)).await;
        }
    });
}

/// RM_DEBUG=1: the web side's errors are printed here (Linux users can send the terminal output in a bug report).
#[tauri::command]
fn debug_log(msg: String) -> bool {
    let on = std::env::var_os("RM_DEBUG").is_some();
    if on && !msg.is_empty() { eprintln!("[web] {}", msg.chars().take(2000).collect::<String>()); }
    on
}

/// Install the downloaded update now (the installer closes the app and opens the new version).
/// A failed install (installer blocked, disk full) keeps the update, so "Atualizar agora" can be tried again.
#[tauri::command]
fn apply_update(app: tauri::AppHandle) -> Result<(), String> {
    let state = app.state::<PendingUpdate>();
    let pending = state.0.lock().unwrap_or_else(|e| e.into_inner()).take();
    let Some((u, bytes)) = pending else { return Err("nenhuma atualização pronta".into()) };
    if let Err(e) = u.install(&bytes) {
        *state.0.lock().unwrap_or_else(|e| e.into_inner()) = Some((u, bytes));
        return Err(e.to_string());
    }
    app.restart();
}

/// Set when the tray icon really exists: only then may the window's X hide the app (otherwise it would vanish).
static TRAY_OK: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    if let Some(code) = listen::child() { std::process::exit(code); } // started to listen, not to play
    // Linux / WebKitGTK: the DMA-BUF renderer shows a black or blank window on NVIDIA and many Wayland setups.
    // Turn it off unless the user chose otherwise (costs nothing visible on other machines).
    #[cfg(target_os = "linux")]
    if std::env::var_os("WEBKIT_DISABLE_DMABUF_RENDERER").is_none() {
        std::env::set_var("WEBKIT_DISABLE_DMABUF_RENDERER", "1");
    }
    tauri::Builder::default()
        // opening the app again while it runs in the tray brings the existing window back (no second player)
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            if let Some(w) = app.get_webview_window("main") { show(&w) }
        }))
        // background mode: the window's X hides to the tray and the music keeps playing; "Sair" in the tray quits
        .on_window_event(|w, ev| {
            if let WindowEvent::CloseRequested { api, .. } = ev {
                // no tray (e.g. GNOME without the AppIndicator extension): X closes the app like any other window
                if w.label() == "main" && TRAY_OK.load(std::sync::atomic::Ordering::Relaxed) {
                    api.prevent_close();
                    let _ = w.hide();
                }
            }
        })
        .on_page_load(|w, p| {
            if w.label() == "main" && matches!(p.event(), tauri::webview::PageLoadEvent::Finished) {
                if let Some(v) = w.app_handle().state::<PendingUpdate>().version() { offer_update(w, &v); }
            }
        })
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_process::init())
        .plugin(tauri_plugin_dialog::init())
        .manage(PendingUpdate::default())
        .manage(discord::Presence::new())
        .invoke_handler(tauri::generate_handler![
            set_opacity, apply_update, debug_log, set_lang,
            online::yt_search, online::yt_list, online::yt_taste, online::yt_audio, online::yt_stream, online::yt_captions, online::yt_diag, ytlogin::yt_login_open, ytlogin::yt_login_status, ytlogin::yt_logout, online::read_audio,
            listen::listen_state, listen::listen_get, listen::listen_drop, listen::listen_song, listen::listen_stop,
            online::dl_list, online::dl_delete, online::dl_open, online::fetch_image, online::dz_api,
            imports::web_page, imports::spotify_playlist,
            localfs::pick_folder, localfs::folder_forget, localfs::folder_list, localfs::read_range, localfs::file_url,
            discord::discord_set, discord::discord_clear, discord::discord_status, discord::discord_config
        ])
        .setup(|app| {
            let Some(win) = app.get_webview_window("main") else { return Ok(()) };

            let items = TRAY.iter().map(|(id, pt, en)| MenuItem::with_id(app, *id, tr(pt, en), true, None::<&str>)).collect::<Result<Vec<_>, _>>()?;
            let [play, prev, next, mini, showi, server, quit] = &items[..] else { unreachable!("TRAY has 7 items") };
            let sep = PredefinedMenuItem::separator(app)?;
            let sep2 = PredefinedMenuItem::separator(app)?;
            // RM_LOCAL=1 at build time → "RizeTune Local": the UI ships inside the app, no server to switch
            let local = option_env!("RM_LOCAL").is_some();
            let menu = if local { Menu::with_items(app, &[play, prev, next, &sep, mini, showi, &sep2, quit])? }
                else { Menu::with_items(app, &[play, prev, next, &sep, mini, showi, server, &sep2, quit])? };
            app.manage(TrayItems(items));

            let mut tray = TrayIconBuilder::with_id("main");
            if let Some(icon) = app.default_window_icon() { tray = tray.icon(icon.clone()); }
            let tray = tray
                .tooltip(tray_tip())
                .menu(&menu)
                .show_menu_on_left_click(false)
                .on_menu_event(|app, ev| {
                    let Some(w) = app.get_webview_window("main") else { return };
                    match ev.id().as_ref() {
                        // quitting with an update downloaded installs it (by design: the next start is the new version)
                        "quit" => {
                            let pending = app.state::<PendingUpdate>().0.lock().unwrap_or_else(|e| e.into_inner()).take();
                            if let Some((u, b)) = pending { let _ = u.install(&b); }
                            app.exit(0)
                        }
                        "show" => show(&w),
                        "server" => {
                            show(&w);
                            let _ = w.eval("location.href = 'tauri://localhost/index.html?change=1'; if (location.protocol !== 'tauri:') location.href = 'http://tauri.localhost/index.html?change=1'");
                        }
                        "mini" => { show(&w); act(&w, "mini") }
                        id => act(&w, id),
                    }
                })
                .on_tray_icon_event(|tray, ev| {
                    if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = ev {
                        if let Some(w) = tray.app_handle().get_webview_window("main") { show(&w) }
                    }
                })
                .build(app);
            // a desktop without a system tray must not stop the player from opening
            match tray {
                Ok(_) => TRAY_OK.store(true, std::sync::atomic::Ordering::Relaxed),
                Err(e) => eprintln!("[rizetune] bandeja indisponível ({e}); o X fecha o app"),
            }

            let _ = win.set_title(APP_NAME);
            mixer::spawn(APP_NAME);
            #[cfg(windows)]
            if local { stream::name_player(&win)?; }
            online::auto_update(app.handle().clone());
            watch_updates(app.handle().clone());
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while running RizeTune")
        .run(|_, ev| if let tauri::RunEvent::Exit = ev { online::kill_children() });
}
