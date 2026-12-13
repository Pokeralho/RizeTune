-- Private chat (direct conversations), media messages, view-once, stickers, shared tracks/playlists
CREATE TABLE conversations (
  id          serial PRIMARY KEY,
  created_at  timestamptz NOT NULL DEFAULT now(),
  last_at     timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE conversation_members (
  conversation_id integer NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
  user_id         integer NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  last_read_id    bigint  NOT NULL DEFAULT 0,
  PRIMARY KEY (conversation_id, user_id)
);
CREATE INDEX conversation_members_user ON conversation_members (user_id);

CREATE TABLE messages (
  id              bigserial PRIMARY KEY,
  conversation_id integer NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
  sender_id       integer NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  kind            text    NOT NULL CHECK (kind IN ('text','image','video','audio','sticker','track','playlist')),
  body            text,
  media_file      text,            -- <sha1>.<ext> in assets/chat
  media_mime      text,
  media_w         integer,
  media_h         integer,
  duration_ms     integer,
  poster_file     text,            -- video poster frame
  track_id        integer REFERENCES tracks(id) ON DELETE SET NULL,
  playlist_id     integer REFERENCES playlists(id) ON DELETE SET NULL,
  view_once       boolean NOT NULL DEFAULT false,
  opened_at       timestamptz,
  media_purged    boolean NOT NULL DEFAULT false,
  deleted_at      timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX messages_conv ON messages (conversation_id, id DESC);

CREATE TABLE stickers (
  id          serial PRIMARY KEY,
  user_id     integer NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  media_file  text    NOT NULL,
  mime        text    NOT NULL,
  w           integer,
  h           integer,
  created_at  timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, media_file)
);
