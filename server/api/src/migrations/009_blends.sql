-- Blends are now an invitation: one asks, the other accepts, and the pair gets a living shared mix.
CREATE TABLE blends (
  id          serial PRIMARY KEY,
  inviter_id  integer NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  invitee_id  integer NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  status      text    NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'active', 'declined')),
  created_at  timestamptz NOT NULL DEFAULT now(),
  accepted_at timestamptz,
  CHECK (inviter_id <> invitee_id)
);
-- one blend per pair, whoever asked first
CREATE UNIQUE INDEX blends_pair ON blends (LEAST(inviter_id, invitee_id), GREATEST(inviter_id, invitee_id));
