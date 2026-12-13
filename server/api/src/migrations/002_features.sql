-- Phase 2–5: ingestion, analysis, lyrics, likes, playlists v2, social

ALTER TABLE tracks
  ADD COLUMN bpm           real,
  ADD COLUMN energy        real,            -- 0..1 (RMS-based)
  ADD COLUMN genre         text,
  ADD COLUMN sha256        text,
  ADD COLUMN has_waveform  boolean NOT NULL DEFAULT false,
  ADD COLUMN lyrics_status text,            -- NULL = not looked up yet | 'synced' | 'plain' | 'none'
  ADD COLUMN source_url    text,            -- where an ingested track came from (yt-dlp)
  ADD COLUMN analyzed_at   timestamptz,
  ADD COLUMN added_by      integer REFERENCES users(id);

CREATE INDEX tracks_needs_analysis ON tracks (id) WHERE analyzed_at IS NULL AND NOT missing;
CREATE INDEX tracks_needs_lyrics   ON tracks (id) WHERE lyrics_status IS NULL AND NOT missing;
CREATE INDEX tracks_title_artist   ON tracks (lower(title), artist_id);

CREATE TABLE likes (
  user_id    integer NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  track_id   integer NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, track_id)
);

-- playlist_tracks v2: stable entry ids + fractional positions (cheap reorder, shows who added each track)
DROP TABLE playlist_tracks;
CREATE TABLE playlist_tracks (
  id          bigserial PRIMARY KEY,
  playlist_id integer NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
  track_id    integer NOT NULL REFERENCES tracks(id),
  position    double precision NOT NULL,
  added_by    integer NOT NULL REFERENCES users(id),
  added_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX playlist_tracks_order ON playlist_tracks (playlist_id, position);
CREATE INDEX playlist_tracks_track ON playlist_tracks (track_id);

CREATE TABLE ingest_jobs (
  id         serial PRIMARY KEY,
  user_id    integer REFERENCES users(id),
  kind       text NOT NULL,                 -- 'ingest' | 'override'
  status     text NOT NULL DEFAULT 'queued',-- queued | running | done | error
  stage      text,
  progress   real NOT NULL DEFAULT 0,
  payload    jsonb NOT NULL,
  track_id   integer REFERENCES tracks(id),
  error      text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ingest_jobs_queue ON ingest_jobs (id) WHERE status = 'queued';
CREATE INDEX ingest_jobs_user  ON ingest_jobs (user_id, id DESC);

ALTER TABLE play_events ADD COLUMN jam_id text;
CREATE INDEX play_events_track ON play_events (track_id);
