-- Playlist import from Spotify / YouTube (YouTube Music)
CREATE TABLE playlist_imports (
  id             serial PRIMARY KEY,
  user_id        integer NOT NULL REFERENCES users(id),
  playlist_id    integer NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
  source         text NOT NULL,          -- 'spotify' | 'youtube'
  url            text NOT NULL,
  title          text,
  total          integer NOT NULL DEFAULT 0,
  existing_count integer NOT NULL DEFAULT 0,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX playlist_imports_playlist ON playlist_imports (playlist_id, id DESC);

ALTER TABLE ingest_jobs
  ADD COLUMN import_id integer REFERENCES playlist_imports(id) ON DELETE SET NULL,
  ADD COLUMN position  double precision;
CREATE INDEX ingest_jobs_import ON ingest_jobs (import_id) WHERE import_id IS NOT NULL;

ALTER TABLE playlists ADD COLUMN source_url text;
