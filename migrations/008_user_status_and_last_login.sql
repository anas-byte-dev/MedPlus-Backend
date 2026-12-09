-- Migration 008: Add user account status (blocked) and last_login_at tracking
ALTER TABLE public.users
    ADD COLUMN IF NOT EXISTS blocked BOOLEAN DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS last_login_at TIMESTAMPTZ;

UPDATE public.users SET blocked = FALSE WHERE blocked IS NULL;
