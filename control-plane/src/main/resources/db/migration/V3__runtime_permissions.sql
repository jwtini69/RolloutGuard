-- Provision rolloutguard_app separately so passwords never appear in migration history.
GRANT USAGE ON SCHEMA public TO rolloutguard_app;
GRANT SELECT, INSERT, UPDATE ON environments, flags, rollouts TO rolloutguard_app;
GRANT SELECT, INSERT ON snapshots, audit_events, command_receipts TO rolloutguard_app;
GRANT USAGE ON SEQUENCE audit_events_id_seq TO rolloutguard_app;
