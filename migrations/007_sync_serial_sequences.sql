-- Migration 007: Synchronize PostgreSQL SERIAL/IDENTITY sequences after bulk/seeded inserts
SELECT setval(pg_get_serial_sequence('public.doctors', 'id'), COALESCE((SELECT MAX(id) FROM public.doctors), 1), true);
SELECT setval(pg_get_serial_sequence('public.appointments', 'id'), COALESCE((SELECT MAX(id) FROM public.appointments), 1), true);
SELECT setval(pg_get_serial_sequence('public.medical_departments', 'id'), COALESCE((SELECT MAX(id) FROM public.medical_departments), 1), true);
SELECT setval(pg_get_serial_sequence('public.patient_triage_cases', 'id'), COALESCE((SELECT MAX(id) FROM public.patient_triage_cases), 1), true);
SELECT setval(pg_get_serial_sequence('public.agent_audit_logs', 'id'), COALESCE((SELECT MAX(id) FROM public.agent_audit_logs), 1), true);
