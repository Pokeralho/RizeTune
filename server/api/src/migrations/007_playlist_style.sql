-- Playlist customization: own cover (stored in the content-addressed cover cache) and accent color
ALTER TABLE playlists ADD COLUMN cover_hash text;
ALTER TABLE playlists ADD COLUMN color text;
