-- Phase 2 (Member A): Add per-user Idempotency-Key support for POST /api/bookings.
-- Nullable so legacy callers without the header continue to create multiple bookings,
-- while any non-null (user_id, idempotency_key) pair is strictly unique at DB level.
SET LOCAL lock_timeout = '5s';

ALTER TABLE public.bookings
    ADD COLUMN idempotency_key VARCHAR(128),
    ADD CONSTRAINT ck_bookings_idempotency_key_normalized
        CHECK (
            idempotency_key IS NULL
            OR (btrim(idempotency_key) <> '' AND idempotency_key = btrim(idempotency_key))
        );

CREATE UNIQUE INDEX uk_bookings_user_idempotency_key
    ON public.bookings (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
