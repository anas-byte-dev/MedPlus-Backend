-- Migration 009: Add profile photo columns for users (avatar_url) and doctors (image_url)
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS avatar_url TEXT;
ALTER TABLE public.doctors ADD COLUMN IF NOT EXISTS image_url TEXT;
