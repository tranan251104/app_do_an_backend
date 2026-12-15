CREATE TABLE active_session_deadlines (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    session_id UUID NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

INSERT INTO active_session_deadlines (user_id, session_id, expires_at)
SELECT id, active_session_id, statement_timestamp() + INTERVAL '5 minutes'
FROM users
WHERE active_session_id IS NOT NULL AND status = 'ACTIVE';
