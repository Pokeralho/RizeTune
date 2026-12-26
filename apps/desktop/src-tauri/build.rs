fn main() {
    // the .exe embeds icons/icon.ico as a Windows resource: re-run when any icon changes (else the old one sticks)
    println!("cargo:rerun-if-changed=icons");
    // declare the app's own commands so capabilities can grant them — also to the remote server origin the app loads
    tauri_build::try_build(
        tauri_build::Attributes::new()
            .app_manifest(tauri_build::AppManifest::new().commands(&["set_opacity", "apply_update", "debug_log", "set_lang", "yt_search", "yt_list", "yt_taste", "yt_audio", "yt_stream", "yt_captions", "listen_state", "listen_get", "listen_drop", "listen_song", "listen_stop", "yt_diag", "yt_login_open", "yt_login_status", "yt_logout", "read_audio", "dl_list", "dl_delete", "dl_open", "fetch_image", "web_page", "spotify_playlist", "pick_folder", "folder_forget", "folder_list", "read_range", "file_url", "dz_api", "discord_set", "discord_clear", "discord_status", "discord_config"])),
    )
    .expect("failed to run tauri build script");
}
