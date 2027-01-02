FROM node:24-alpine
LABEL org.opencontainers.image.title="RizeTune server" \
      org.opencontainers.image.description="RizeTune: self-hosted music streaming (API + worker)" \
      org.opencontainers.image.source="https://github.com/Pokeralho/RizeTune" \
      org.opencontainers.image.licenses="GPL-3.0-or-later"
# FFmpeg: analysis (ReplayGain, Waveseek, BPM) and on-demand Opus transcodes.
# yt-dlp is only used by the optional "Caçar" web ingestion (INGEST_ENABLED=true); build with
# --build-arg WITH_YTDLP=false for an image without it.
ARG WITH_YTDLP=true
# apk upgrade: pick up Alpine security fixes released after the node base image was built.
RUN apk upgrade --no-cache \
 && apk add --no-cache ffmpeg ca-certificates \
 && if [ "$WITH_YTDLP" = "true" ]; then \
      apk add --no-cache python3 py3-pip \
      && pip install --no-cache-dir --break-system-packages "yt-dlp[default]" \
      && yt-dlp --version; \
    fi \
 && ffmpeg -version | head -1
WORKDIR /app
ENV NODE_ENV=production
COPY package.json package-lock.json* ./
# npm, npx and corepack are only needed to install: the server runs with plain `node`, and npm's own
# bundled dependencies (tar, etc.) would otherwise ship, and be flagged by scanners, in every image.
RUN (npm ci --omit=dev || npm install --omit=dev) \
 && npm cache clean --force \
 && rm -rf /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/corepack \
           /usr/local/bin/npm /usr/local/bin/npx /usr/local/bin/corepack /root/.npm
COPY src ./src
USER node
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=3s CMD wget -qO- http://127.0.0.1:3000/api/health || exit 1
CMD ["node", "src/index.ts"]
