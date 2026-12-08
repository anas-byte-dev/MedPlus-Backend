-- ============================================================
-- Migration 004: Harden RLS Role Security & Add Performance Indexes
-- ============================================================

-- Performance indexes for frequently filtered columns
CREATE INDEX IF NOT EXISTS idx_appointments_hospital      ON public.appointments(hospital);
CREATE INDEX IF NOT EXISTS idx_appointments_patient_phone ON public.appointments(patient_phone);
CREATE INDEX IF NOT EXISTS idx_doctors_hospital           ON public.doctors(hospital);
CREATE INDEX IF NOT EXISTS idx_doctors_rating             ON public.doctors(rating DESC);

-- Prevent self-escalation of role during client-side Supabase profile inserts/updates
DROP POLICY IF EXISTS "users_insert_own" ON public.users;
CREATE POLICY "users_insert_own" ON public.users
    FOR INSERT
    WITH CHECK (auth.uid() = id AND role = 'ROLE_PATIENT');

DROP POLICY IF EXISTS "users_update_own" ON public.users;
CREATE POLICY "users_update_own" ON public.users
    FOR UPDATE
    USING (auth.uid() = id)
    WITH CHECK (
        auth.uid() = id
        AND role = (SELECT u.role FROM public.users u WHERE u.id = auth.uid())
    );
