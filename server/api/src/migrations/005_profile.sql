-- Per-user customization (synced across devices)
ALTER TABLE users
  ADD COLUMN display_name text,
  ADD COLUMN avatar_hash  text,
  ADD COLUMN prefs        jsonb NOT NULL DEFAULT '{}'::jsonb;  -- { accent, accent2, city, lat, lon, ... }
