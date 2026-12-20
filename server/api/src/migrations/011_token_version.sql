-- Bumped on every password change/reset; JWTs carry the version they were issued with, so older ones stop working.
ALTER TABLE users ADD COLUMN token_version integer NOT NULL DEFAULT 0;
