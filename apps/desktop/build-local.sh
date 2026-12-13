set -e
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq libwebkit2gtk-4.1-dev libayatana-appindicator3-dev librsvg2-dev patchelf file libxdo-dev libssl-dev curl xdg-utils >/dev/null
# GStreamer plugins get bundled into the AppImage (bundleMediaFramework): M4A/AAC/Opus play on any distro
apt-get install -y -qq gstreamer1.0-plugins-base gstreamer1.0-plugins-good gstreamer1.0-plugins-bad gstreamer1.0-libav >/dev/null
curl -fsSL https://deb.nodesource.com/setup_20.x | bash - >/dev/null && apt-get install -y -qq nodejs >/dev/null
useradd -m -u 2001 builder
chown -R 2001:2001 /src
runuser -u builder -- bash -lc "set -e; export PATH=/usr/local/cargo/bin:\$PATH CARGO_HOME=/src/.cargo RUSTUP_HOME=/usr/local/rustup APPIMAGE_EXTRACT_AND_RUN=1 NO_STRIP=true RM_LOCAL=1; cd /src && npm ci --silent && npx tauri build --bundles deb,appimage --config src-tauri/tauri.local.conf.json"
rm -rf /src/out-local && mkdir -p /src/out-local && cp /src/src-tauri/target/release/bundle/deb/*Local*.deb /src/src-tauri/target/release/bundle/appimage/*Local*.AppImage /src/out-local/
chown -R 1000:1000 /src
ls -la /src/out-local
