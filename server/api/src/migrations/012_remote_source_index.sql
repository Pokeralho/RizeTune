-- remote tracks are looked up by their source video when imported again
CREATE INDEX IF NOT EXISTS tracks_remote_source_url ON tracks (source_url) WHERE remote;
