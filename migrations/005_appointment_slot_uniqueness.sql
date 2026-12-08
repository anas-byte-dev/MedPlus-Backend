-- ============================================================
-- Migration 005: Atomic Double-Booking Prevention & Slot Uniqueness
-- ============================================================

ALTER TABLE public.appointments
    ADD COLUMN IF NOT EXISTS active_slot_key VARCHAR(120);

-- Deduplicate any legacy active duplicate slots before creating unique constraint (keep earliest row)
WITH ranked AS (
    SELECT id,
           ROW_NUMBER() OVER (PARTITION BY doctor_id, appointment_date, time_slot ORDER BY id ASC) AS rn
    FROM public.appointments
    WHERE status <> 'CANCELLED'
)
UPDATE public.appointments a
SET status = 'CANCELLED',
    active_slot_key = NULL
FROM ranked r
WHERE a.id = r.id
  AND r.rn > 1;

-- Backfill active_slot_key for active (non-cancelled) appointments
UPDATE public.appointments
SET active_slot_key = doctor_id::text || '|' || appointment_date::text || '|' || UPPER(TRIM(time_slot))
WHERE status <> 'CANCELLED'
  AND active_slot_key IS NULL;

UPDATE public.appointments
SET active_slot_key = NULL
WHERE status = 'CANCELLED';

-- Unique constraint on active_slot_key + partial unique index on (doctor_id, appointment_date, time_slot)
CREATE UNIQUE INDEX IF NOT EXISTS uq_appointments_active_slot_key
    ON public.appointments (active_slot_key)
    WHERE active_slot_key IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_active_doctor_appointment_slot
    ON public.appointments (doctor_id, appointment_date, time_slot)
    WHERE status <> 'CANCELLED';
