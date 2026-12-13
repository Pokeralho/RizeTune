CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE users (
  id            serial PRIMARY KEY,
  username      text NOT NULL UNIQUE,
  password_hash text NOT NULL,
  is_admin      boolean NOT NULL DEFAULT false,
  created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE artists (
  id         serial PRIMARY KEY,
  name       text NOT NULL UNIQUE,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX artists_name_trgm ON artists USING gin (lower(name) gin_trgm_ops);

CREATE TABLE albums (
  id         serial PRIMARY KEY,
  artist_id  integer NOT NULL REFERENCES artists(id),
  title      text NOT NULL,
  year       integer,
  cover_hash text,                       -- sha1 of source image; files at ASSETS_DIR/covers/<hash>/<size>.webp
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (artist_id, title)
);
CREATE INDEX albums_title_trgm ON albums USING gin (lower(title) gin_trgm_ops);

CREATE TABLE tracks (
  id                  serial PRIMARY KEY,
  album_id            integer NOT NULL REFERENCES albums(id),
  artist_id           integer NOT NULL REFERENCES artists(id),
  title               text NOT NULL,
  track_no            integer,
  disc_no             integer,
  duration_ms         integer,
  isrc                text,
  path                text NOT NULL UNIQUE,  -- relative to LIBRARY_DIR, posix separators
  size_bytes          bigint NOT NULL,
  mtime_ms            bigint NOT NULL,
  container           text,
  codec               text,
  lossless            boolean,
  bitrate             integer,
  sample_rate         integer,
  bit_depth           integer,
  channels            integer,
  replaygain_track_db real,
  replaygain_album_db real,
  search_text         text NOT NULL,
  missing             boolean NOT NULL DEFAULT false,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX tracks_album_idx  ON tracks (album_id, disc_no, track_no);
CREATE INDEX tracks_artist_idx ON tracks (artist_id);
CREATE INDEX tracks_isrc_idx   ON tracks (isrc) WHERE isrc IS NOT NULL;
CREATE INDEX tracks_search_trgm ON tracks USING gin (search_text gin_trgm_ops);

-- Phase 3+ (schema reserved now so play history is never lost)
CREATE TABLE playlists (
  id          serial PRIMARY KEY,
  owner_id    integer NOT NULL REFERENCES users(id),
  name        text NOT NULL,
  description text,
  collaborative boolean NOT NULL DEFAULT false,
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE playlist_tracks (
  playlist_id integer NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
  position    integer NOT NULL,
  track_id    integer NOT NULL REFERENCES tracks(id),
  added_by    integer NOT NULL REFERENCES users(id),
  added_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (playlist_id, position)
);

-- Append-only listening log (offline events sync later, idempotent via client_event_id)
CREATE TABLE play_events (
  id              bigserial PRIMARY KEY,
  user_id         integer NOT NULL REFERENCES users(id),
  track_id        integer NOT NULL REFERENCES tracks(id),
  client_event_id text NOT NULL,
  started_at      timestamptz NOT NULL,
  played_ms       integer NOT NULL,
  completed       boolean NOT NULL DEFAULT false,
  skipped         boolean NOT NULL DEFAULT false,
  device          text,
  source          text,                   -- 'library' | 'playlist' | 'shuffle' | 'smart' | 'jam' ...
  received_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, client_event_id)
);
CREATE INDEX play_events_user_time ON play_events (user_id, started_at);
