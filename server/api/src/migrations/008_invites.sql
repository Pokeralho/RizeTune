-- Invites: any member can bring a friend in; we remember who invited whom.
ALTER TABLE users
  ADD COLUMN invited_by    integer REFERENCES users(id) ON DELETE SET NULL,
  ADD COLUMN last_login_at timestamptz;
CREATE INDEX users_invited_by ON users (invited_by);
