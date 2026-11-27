ALTER TABLE movie
  ADD KEY idx_pid_release (pid, release_stamp),
  ADD KEY idx_pid_hits (pid, hits),
  ADD KEY idx_pid_update (pid, update_stamp);