//! Windows Volume Mixer: the sound actually plays from WebView2's audio process (msedgewebview2.exe), so
//! Windows lists it as "Microsoft Edge WebView2". This watcher finds the audio sessions owned by our own
//! process tree and renames them to the app name with the app icon, so the mixer shows "RizeTune".

#[cfg(windows)]
pub fn spawn(name: &'static str) {
    std::thread::spawn(move || unsafe { run(name) });
}

#[cfg(not(windows))]
pub fn spawn(_name: &'static str) {}

#[cfg(windows)]
unsafe fn run(name: &str) {
    use std::collections::HashSet;
    use windows::core::{Interface, GUID, HSTRING, PCWSTR};
    use windows::Win32::Foundation::CloseHandle;
    use windows::Win32::Media::Audio::*;
    use windows::Win32::System::Com::*;
    use windows::Win32::System::Diagnostics::ToolHelp::*;

    if CoInitializeEx(None, COINIT_MULTITHREADED).is_err() { return; }
    let me = std::process::id();
    let icon = std::env::current_exe().map(|p| format!("{},0", p.display())).unwrap_or_default();
    let (hname, hicon) = (HSTRING::from(name), HSTRING::from(icon.as_str()));
    let ctx = GUID::zeroed();

    // all processes descending from us (WebView2 browser → utility/audio processes)
    let tree = || -> HashSet<u32> {
        let mut set = HashSet::from([me]);
        let Ok(snap) = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0) else { return set };
        let mut all = Vec::new();
        let mut e = PROCESSENTRY32W { dwSize: std::mem::size_of::<PROCESSENTRY32W>() as u32, ..Default::default() };
        if Process32FirstW(snap, &mut e).is_ok() {
            loop {
                all.push((e.th32ProcessID, e.th32ParentProcessID));
                if Process32NextW(snap, &mut e).is_err() { break; }
            }
        }
        let _ = CloseHandle(snap);
        loop {
            let before = set.len();
            for &(pid, parent) in &all { if set.contains(&parent) { set.insert(pid); } }
            if set.len() == before { break set; }
        }
    };

    let Ok(devices) = CoCreateInstance::<_, IMMDeviceEnumerator>(&MMDeviceEnumerator, None, CLSCTX_ALL) else { return };
    let mut done: HashSet<(u32, String)> = HashSet::new();
    loop {
        let ours = tree();
        if let Ok(list) = devices.EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE) {
            for d in 0..list.GetCount().unwrap_or(0) {
                let Ok(dev) = list.Item(d) else { continue };
                let Ok(mgr) = dev.Activate::<IAudioSessionManager2>(CLSCTX_ALL, None) else { continue };
                let Ok(sessions) = mgr.GetSessionEnumerator() else { continue };
                for i in 0..sessions.GetCount().unwrap_or(0) {
                    let Ok(s) = sessions.GetSession(i) else { continue };
                    let Ok(s2) = s.cast::<IAudioSessionControl2>() else { continue };
                    let Ok(pid) = s2.GetProcessId() else { continue };
                    if pid == 0 || !ours.contains(&pid) { continue; }
                    let take = |p: windows::core::PWSTR| { let v = p.to_string().unwrap_or_default(); CoTaskMemFree(Some(p.0 as *const _)); v };
                    let id = s2.GetSessionInstanceIdentifier().map(take).unwrap_or_default();
                    let current = s.GetDisplayName().map(take).unwrap_or_default();
                    if current == name && done.contains(&(pid, id.clone())) { continue; }
                    let _ = s.SetDisplayName(PCWSTR(hname.as_ptr()), &ctx);
                    let _ = s.SetIconPath(PCWSTR(hicon.as_ptr()), &ctx);
                    done.insert((pid, id));
                }
            }
        }
        std::thread::sleep(std::time::Duration::from_secs(2));
    }
}
