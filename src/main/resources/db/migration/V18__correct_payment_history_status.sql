UPDATE ledger_transactions lt
SET status = pi.status
FROM payment_intents pi
WHERE pi.transaction_id = lt.id
  AND pi.provider = 'MOCK' AND lt.type = 'TOP_UP'
  AND pi.status IN ('CANCELLED', 'EXPIRED') AND lt.status = 'FAILED';

-- The old expiry job and the final rejected OTP both wrote FAILED.
-- Preserve confirmed OTP lockouts and rows without a matching challenge.
UPDATE ledger_transactions lt
SET status = 'EXPIRED'
FROM transfer_requests tr
JOIN smart_otp_transaction_challenges c ON c.transaction_id = tr.transaction_id
WHERE tr.transaction_id = lt.id
  AND lt.type = 'UTILITY_DEMO' AND tr.recipient_type = 'UTILITY_DEMO'
  AND lt.status = 'FAILED' AND lt.updated_at >= tr.expires_at
  AND c.attempt_count < 5 AND c.consumed_at IS NULL;
