-- Streaming-only ("remote") tracks: catalog entries whose audio is proxied on demand and never stored.
ALTER TABLE tracks ADD COLUMN remote boolean NOT NULL DEFAULT false;
CREATE INDEX tracks_remote ON tracks (id) WHERE remote;
ALTER TABLE playlist_imports ADD COLUMN mode text NOT NULL DEFAULT 'download'; -- 'download' | 'stream'
