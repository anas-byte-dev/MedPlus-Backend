-- Migration 006: Add country and state columns to doctors table and backfill regional hubs
ALTER TABLE public.doctors
    ADD COLUMN IF NOT EXISTS country VARCHAR(120),
    ADD COLUMN IF NOT EXISTS state VARCHAR(120);

UPDATE public.doctors
SET country = 'India'
WHERE country IS NULL OR btrim(country) = '';

UPDATE public.doctors
SET state = 'Bihar'
WHERE (state IS NULL OR btrim(state) = '')
  AND (lower(city) LIKE '%muzaffarpur%' OR lower(city) LIKE '%patna%');

UPDATE public.doctors
SET state = 'Delhi'
WHERE (state IS NULL OR btrim(state) = '')
  AND lower(city) LIKE '%delhi%';
