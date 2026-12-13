-- Per-song grades: 1..6, shown as C..SSS (Ghoul / Humano themes) or Rank 3..Special Class (CCG theme).
CREATE TABLE track_grades (
  user_id    integer  NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  track_id   integer  NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
  grade      smallint NOT NULL CHECK (grade BETWEEN 1 AND 6),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, track_id)
);
CREATE INDEX track_grades_user_grade ON track_grades (user_id, grade DESC, updated_at DESC);
