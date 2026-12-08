# MedPlus Backend — Spring Boot Healthcare API

Spring Boot 4 (Java 25) REST API for **MedPlus Specialist Healthcare & OPD**.

- **Repository:** https://github.com/anas-byte-dev/MedPlus-Backend
- **Frontend Repository:** https://github.com/anas-byte-dev/MedPlus-Frontend

## Key Features

- **JWT & Supabase Auth Verification:** Verifies locally signed HS512 JWTs (`JwtUtils`) and cryptographically validates Supabase access tokens against Supabase Auth (`/auth/v1/user`) with bounded short-TTL caching.
- **Role-Based Access Control:** Enforces `ROLE_PATIENT`, `ROLE_DOCTOR`, `ROLE_HOSPITAL`, `ROLE_TRIAGE_NURSE`, and `ROLE_ADMIN` via Spring Security (`@PreAuthorize` + service-level ownership checks).
- **In-Memory Catalog Caching:** `DoctorService` caches specialist listings and filter metadata (`@Cacheable`) and exposes `/api/doctors/bootstrap` for single-request frontend initialization.
- **N+1 Query Prevention & Atomic Slot Conflict Guard:** `AppointmentService` batch-loads doctor metadata, exposes live slot availability (`GET /api/appointments/availability`), enforces `PESSIMISTIC_WRITE` row locks + `active_slot_key` uniqueness (`409 Conflict`), and releases slots on cancellation.
- **Gemini AI Guidance:** `GeminiClient` integrates Google Gemini (`gemini-2.5-flash` / `gemini-2.5-flash-lite`) with IP rate limiting (`15 req/min`), non-diagnostic safety notices, and structured clinical fallback.

## Running Locally & Tests

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

Run tests (isolated H2 PostgreSQL-mode test database):
```powershell
mvn test
```

## Key Endpoints

- `GET /api/health` — Service & DB connectivity status
- `POST /api/auth/login`, `POST /api/auth/register`, `GET /api/auth/me`, `GET /api/auth/users` (Admin)
- `GET /api/doctors`, `GET /api/doctors/bootstrap`, `POST /api/doctors` (Hospital/Admin)
- `GET /api/appointments/availability?doctorId={id}&date={YYYY-MM-DD}` — Real-time 30-min OPD slot availability (`Asia/Kolkata`, `no-store`)
- `POST /api/appointments`, `GET /api/appointments` (role-scoped), `GET /api/appointments/ref/{bookingRef}`, `PATCH /api/appointments/{id}/status`, `PATCH /api/appointments/{id}/cancel`
- `GET /api/departments`, `POST /api/departments`
- `POST /api/agent/chat` (rate-limited), `GET /api/agent/config`, `GET /api/agent/admin-config` (Admin), `POST /api/agent/config` (Admin)
