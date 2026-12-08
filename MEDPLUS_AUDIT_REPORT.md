# MedPlus Healthcare — Complete Codebase & Architecture Audit Report

**Project:** MedPlus Specialist Healthcare & OPD  
**Audited Scope:** `MedPlus/frontend` (React 19 + Vite), `MedPlus/backend` (Java 25 + Spring Boot 4.1.1), `MedPlus/supabase` (PostgreSQL migrations), and live deployment (`https://medplus-specialist-healthcare-and-opd.vercel.app/` + `https://medplus-backend-brkh.onrender.com`).

---

## 1. Existing Architecture Overview

- **Frontend (`frontend/`)**: React 19 + Vite 8 SPA (`src/App.jsx`) using local state (`activeTab`) instead of URL-based routing. Uses Axios (`src/api.js`) to call the Spring Boot REST API and `@supabase/supabase-js` (`src/lib/supabaseClient.js`) for authentication (`AuthContext.jsx`). Generates A4 OPD PDF passes client-side via `jspdf`.
- **Backend (`backend/`)**: Spring Boot 4.1.1 (Java 25) REST API with Spring Security, Spring Data JPA, Hibernate, PostgreSQL driver (Supabase pooler), OpenAPI/Swagger (`springdoc`), and an AI clinical module (`GeminiClient`, `AutonomousAgentService`, 4 rule-based `AgentTool` implementations, and strategy-based triage scoring).
- **Database (`supabase/migrations/`)**: PostgreSQL schema with `users`, `doctors`, `appointments`, `medical_departments`, `patient_triage_cases`, `ai_chat_logs`, `agent_audit_logs`, and `department_protocols`, with RLS enabled on core tables.

---

## 2. Verified Working Features (Baseline)

1. **Public Doctor Directory Read (`GET /api/doctors`)**: Returns 41 seeded specialists across Muzaffarpur, Patna, and Delhi NCR (`200 OK`, 23,006 bytes on live backend).
2. **Filter Metadata Endpoints (`GET /api/doctors/cities`, `/hospitals`, `/specialties`)**: Return distinct values from PostgreSQL.
3. **Database Connectivity**: Live Render backend `/api/health` reports `database: CONNECTED` against Supabase PostgreSQL pooler.
4. **PDF Pass Generation (`frontend/src/utils/pdfGenerator.js`)**: Generates structured A4 OPD consultation slips using `jsPDF`.
5. **Triage Scoring Unit Tests (`VitalSignsAcuityStrategyTest`)**: 2/2 JUnit unit tests pass.
6. **Frontend Production Build (`vite build`)**: Builds cleanly (`dist/`), though with bundle size warnings and 52 `oxlint` warnings.

---

## 3. Critical Broken Features & Functional Bugs

### 3.1 Backend & API Contract Mismatches
1. **Doctor Keyword Search Broken (`DoctorAppointments.jsx` vs `DoctorController.java`)**:
   - Frontend sends `?q=...` (`DoctorAppointments.jsx:108`), while `DoctorController.getDoctors` expects `@RequestParam(required = false) String query` (`DoctorController.java:28`). Typing in the search bar does not filter via backend, and `onChange` doesn't trigger search automatically.
2. **Hospital Panel Wards & Beds Show Fake Fallback Data (`HospitalPanel.jsx:414-423`)**:
   - Frontend reads `dept.totalBeds`, `dept.occupiedBeds`, and `dept.headOfDepartment`, while `DepartmentDtos.DepartmentResponse` returns `bedCapacity`, `currentOccupancy`, and `headPhysician`. Every ward card therefore renders hardcoded fallbacks (`40`, `28`, `Chief Medical Officer`).
3. **Doctor Card Phone & Advisory Notes Broken (`DoctorAppointments.jsx:788, 819`)**:
   - Frontend references `doctor.contactPhone` (always undefined → dials hardcoded `+919800000000`) and `doctor.institutionalNotes` (entity field is `verificationNote`).
4. **Appointment Reference Lookup Route Mismatch (`SecurityConfig.java:83` vs `AppointmentController.java:42`)**:
   - `SecurityConfig` permits `/api/appointments/reference/**`, whereas the controller exposes `/api/appointments/ref/{bookingRef}` — causing unauthenticated lookup by reference to fail with 401.
5. **Booking Confirmation & Guest Consultations Broken Flow (`DoctorAppointments.jsx:130-150`)**:
   - Unauthenticated users clicking "My Consultations" trigger `GET /api/appointments`, which returns `401 Unauthorized` (since `SecurityConfig` requires authentication for `/api/appointments`). The UI swallows the error (`console.error` only) and falsely displays *"No scheduled appointments found"*.
6. **Registration Role & Metadata Dropped (`AuthContext.jsx:111-154` vs `Login.jsx:83-94`)**:
   - `Login.jsx` passes `hospital`, `departmentName`, and `medicalLicense` to `register()`, but `AuthContext.register()` destructures only `{ fullName, email, password, phone, role }` and ignores the clinical fields. Furthermore, when email confirmation is enabled in Supabase, `session` is `null` during `signUp`, so `supabase.from('users').upsert(...)` runs without `auth.uid()` and can fail RLS checks.
7. **Spring Boot Integration Test Fails (`MedpulseBackendApplicationTests.contextLoads`)**:
   - Running `mvn test` fails (`1 error / 3 tests`) because `src/test/resources/application.yml` is missing and `@SpringBootTest` attempts to connect to `localhost:5432/medplus` PostgreSQL instead of an isolated H2 test database.
8. **Hospital Panel Default Fallback (`HospitalPanel.jsx:30`)**:
   - Falls back to `'Prasad Hospital'` if `user?.hospital` is missing; footer links allow unauthenticated users to switch to `patient`, `doctor`, or `hospital` panels with no auth guard (`App.jsx:71-85`).

---

## 4. Security Vulnerabilities (High / Critical)

1. **CRITICAL — Unverified Supabase JWT Signature Bypass (`JwtUtils.java:103-119`)**:
   - `isValidSupabaseToken()` base64-decodes the JWT payload and checks only whether `iss` contains `"supabase"` and `exp > now`. **It never verifies the cryptographic signature.** Anyone can craft an unsigned token with `"iss": "supabase"` and `"email": "admin@medplus.com"` to impersonate any user, doctor, or super admin.
2. **CRITICAL — Unprotected Privilege Escalation in Public Registration (`Login.jsx:483-502`, `AuthService.java:57`, `AuthContext.jsx:111`)**:
   - Both the UI (`Login.jsx`) and backend (`POST /api/auth/register`) allow any anonymous visitor to self-register with `ROLE_ADMIN`, `ROLE_HOSPITAL`, or `ROLE_DOCTOR`.
3. **HIGH — Missing Role & Ownership Authorization on Clinical Endpoints**:
   - `GET /api/auth/users` (`AuthController.java:53`) has no `@PreAuthorize("hasRole('ADMIN')")` — any authenticated patient can dump all user accounts.
   - `GET /api/appointments` (`AppointmentController.java:31`) has no role/ownership enforcement — any authenticated user can pass no parameters or arbitrary `email`/`hospital` params to read other patients' PII, phone numbers, and symptoms.
   - `PATCH /api/appointments/{id}/status` and `PATCH /api/appointments/{id}/cancel` (`AppointmentController.java:48, 57`) have no `@PreAuthorize` or ownership verification — any user can cancel or complete any appointment.
   - `POST /api/doctors` (`DoctorController.java:57`) has no `@PreAuthorize` — any patient can register doctors.
   - `GET /api/agent/audit-logs` (`AgentController.java:39`) exposes clinical audit logs without admin/staff role checks.
   - `GET /api/triage` and `GET /api/triage/{id}` (`PatientTriageCaseController.java:31, 39`) lack clinical staff role guards.
4. **HIGH — Sensitive Database Infrastructure Exposed on Public Health Check (`HealthController.java:29-33`)**:
   - Live `GET /api/health` publicly returns `dbUser`, `dbUrl` (including Supabase project ref `mddqyuoewsrcnmklvzhp` and pooler host), and raw `dbError` exceptions.
5. **MEDIUM — Public Exposure of AI Configuration & Error Internals (`AgentController.java:45`)**:
   - `GET /api/agent/config` is `permitAll()` and returns `maskedKey`, `availableModels`, and `lastError` to unauthenticated visitors.
   - `AdminPanel.jsx:696-726` includes "Show/Copy API Key" controls for server credentials and writes runtime config to `medpulse-ai.properties` on disk (`GeminiClient.java:380`).
6. **MEDIUM — Hardcoded Permissive CORS (`SecurityConfig.java:57`)**:
   - `allowedOriginPatterns("*")` combined with `allowCredentials(true)` permits any origin to make credentialed requests.
7. **MEDIUM — Global Exception Message Leakage (`GlobalExceptionHandler.java:95`)**:
   - Returns raw `ex.getMessage()` on 500 errors instead of a safe generic message.

---

## 5. Performance Bottlenecks & Slow Loading Root Causes

Measured live baseline (`https://medplus-backend-brkh.onrender.com` & `frontend/dist`):
- **Live `/api/doctors`**: `1,913 ms` (23,006 bytes)
- **Live `/api/doctors/cities`**: `2,162 ms` (31 bytes)
- **Live `/api/doctors/hospitals`**: `2,263 ms` (443 bytes)
- **Live `/api/doctors/specialties`**: `769 ms` (1,127 bytes)
- **Live `/api/agent/config`**: `390 ms`
- **Frontend Main JS Bundle (`dist/assets/index-qNU3sk-Q.js`)**: `1,062.76 kB` (`307.51 kB` gzipped), plus `html2canvas` (`199.48 kB`), `index.es` (`151.37 kB`), `purify.es` (`28.08 kB`) = **`1,441.70 kB` total JS**.

Root causes identified:
1. **Excessive & Redundant API Requests on Initial Load & Filtering**:
   - `App.jsx:40` calls `GET /api/agent/config` on mount for every guest visitor even when the AI page is never opened.
   - `DoctorAppointments.jsx:110-115` executes **4 separate API requests** (`/api/doctors`, `/cities`, `/hospitals`, `/specialties`) on initial load **and repeats all 4 requests every time a city/hospital/specialty filter changes**.
2. **Backend In-Memory Filtering & Lack of Caching**:
   - `DoctorService.getDoctors()` fetches all doctors every request and filters in Java; `cities`, `hospitals`, `specialties` hit Supabase PostgreSQL across the network on every request with no caching (`@Cacheable` / in-memory cache) even though this catalog rarely changes.
3. **Sequential API Requests (`HospitalPanel.jsx:64-74`)**:
   - Fetches doctors, appointments, and departments sequentially with 3 separate `await`s instead of `Promise.all`.
4. **N+1 Database Query in `AppointmentService.mapToResponse` (`AppointmentService.java:147-154`)**:
   - For each appointment missing `doctorQualifications` or `doctorDesignation`, runs `doctorRepository.findById(...)` inside the mapping loop.
5. **Eager Collection Fetching & Unindexed Filters**:
   - `MedicalDepartment.clinicalProtocols` uses `FetchType.EAGER` (`MedicalDepartment.java:44`).
   - `Doctor` lacks database indexes on `rating` or composite `(city, specialty)` in JPA; `Appointment` entity lacks JPA `@Index` definitions (relying only on SQL migration 001).
6. **Zero Code-Splitting & Heavy Synchronous Dependencies (`App.jsx`, `DoctorAppointments.jsx`)**:
   - All 7 pages (`AdminPanel`, `HospitalPanel`, `DoctorPanel`, `PatientPanel`, `AiHealthAssistant`, `Login`, `DoctorAppointments`) and `jspdf` (which bundles `html2canvas`, `canvg`, `dompurify`) are statically imported into the initial entry chunk (`1.06 MB`!).
7. **Unused Assets & Dependencies**:
   - `canvas-confetti` is installed in `package.json` but unused.
   - `MetricCard.jsx`, `assets/hero.png`, `assets/react.svg`, `assets/vite.svg`, `public/icons.svg` are unused.
   - `index.css` duplicates the Google Fonts `@import` already loaded in `index.html`.
8. **Missing HTTP Gzip Compression in Spring Boot**:
   - `application.yml` does not enable `server.compression.enabled=true` for JSON responses.

---

## 6. UI/UX & "AI-Generated" Aesthetic Problems

1. **Theme Contrast Bugs (Light vs Dark Mode Mismatches)**:
   - `MetricCard.jsx:26`: hardcoded `color: '#ffffff'` on light background.
   - `DoctorAppointments.jsx:608, 987, 1039`: hardcoded `color: '#f8fafc'` (invisible light text on light cards).
   - `DoctorAppointments.jsx:942-945`: hardcoded dark search input (`rgba(2,6,23,0.6)` + white text) inside light card.
   - `DoctorAppointments.jsx:1601`: hardcoded `#090e1a` dark cancel modal inside light theme.
   - `DoctorAppointments.jsx:795`: `#fde047` pale yellow text on light background.
2. **Hardcoded Fake / Stale Counts & Marketing Clutter**:
   - `DoctorAppointments.jsx:320-328, 448-462`: hardcoded `"41 Verified Specialist Doctors"`, `"Muzaffarpur (10)"`, `"Delhi NCR (10)"`, `"Patna (21)"` instead of dynamic counts from live data.
   - `AdminPanel.jsx:351-367`: hardcoded `"10 Specialists"`, `"15 Specialists"`, `"16 Specialists"`.
   - `Login.jsx:410, 683`: developer/academic phrasing (*"Store in Database"*, *"Quick 1-Click Evaluation Logins for Grading"*, *"DBMS"*) makes the product feel like a student demo rather than a real healthcare platform.
3. **Excessive Inline Styles & Inconsistent Components**:
   - 1,647-line `DoctorAppointments.jsx` and 871-line `AdminPanel.jsx` contain hundreds of inline style objects, duplicated search bars, duplicated modal overlays, and inconsistent card spacing.
4. **Missing Skeleton Loaders & Poor Empty/Error States**:
   - Uses a tiny pulsing dot (`live-pulse-indicator`) or spinner text instead of clean skeleton cards/rows; several panels swallow API errors into `console.error` with no retry button or error banner.
5. **No URL Routing**:
   - Browser Back/Forward and refresh lose the active page because navigation relies purely on React `useState('directory')`.

---

## 7. Gemini AI Integration Issues

1. **Unverified Model Names**: Configured defaults include `gemini-3.8-flash`, `gemini-3.7-flash`, `gemini-3.5-flash` (`GeminiClient.java:26-32`, `AdminPanel.jsx:772`) which are non-standard/likely invalid Gemini API model IDs, causing fallback retries on every call before falling back or hitting `gemini-flash-latest`.
2. **No Rate Limiting or Abuse Protection**: `POST /api/agent/chat` is `permitAll()` with no per-IP/session rate limit, allowing unbounded Gemini API quota consumption.
3. **Persona & Medical Safety Gaps**: Calls itself `"Dr. MedPlus AI"` (implying a physician persona) and lacks an explicit server-enforced non-diagnostic medical disclaimer in the response/system prompt, while rule-based fallback hardcodes specific doctor names even if they aren't queried from DB.
4. **No Conversational History / Unnecessary Tool Triggers**: `AutonomousAgentService.chat()` triggers keyword-matched tools using `clinicalContext.toString()` (which is empty for general patients without a `patientCaseId`, saving useless `AgentAuditLog` DB rows on normal chat messages!).

---

## 8. Recommended Fix Plan

1. **Security & Auth**: Enforce cryptographic JWT validation (HMAC/HS256 via `JWT_SECRET` or Supabase JWKS/HS256 secret), restrict public registration to `ROLE_PATIENT`, enforce `@PreAuthorize` and ownership checks across all controllers, sanitize `/api/health` and `/api/agent/config`, lock down CORS via `ALLOWED_ORIGINS`.
2. **Backend Performance & Tests**: Add response compression, cache doctor catalog & filter metadata, fix N+1 query in `AppointmentService`, push doctor filtering/pagination to DB/specification or indexed cache, add `src/test/resources/application.yml` (H2) + comprehensive controller/service tests.
3. **Frontend Engineering & Speed**: Lazy-load role pages and `pdfGenerator`, remove unused packages (`canvas-confetti`) and dead files, deduplicate filter metadata into 1 cached call or derive from cached doctors, debounce search, add clean URL hash/path routing, and add skeleton loaders + error recovery states.
4. **UI/UX Redesign**: Build a cohesive clinical design system (`index.css` tokens + reusable UI components), fix all light/dark contrast bugs, remove hardcoded counts/student-demo labels, modularize giant page files, and ensure full responsiveness & accessibility.
5. **Gemini AI Hardening**: Update model list to valid Gemini models (`gemini-2.5-flash`, `gemini-2.5-flash-lite`, `gemini-flash-latest`), add rate limiting, prevent unnecessary tool DB writes when no `patientCaseId` is active, enforce clear non-physician medical disclaimer, and improve error/loading UX.
