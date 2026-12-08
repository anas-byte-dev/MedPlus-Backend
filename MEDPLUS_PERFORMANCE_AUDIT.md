# MedPlus Healthcare — Performance Audit (`MEDPLUS_PERFORMANCE_AUDIT.md`)

**Scope:** Live production endpoints (`https://medplus-specialist-healthcare-and-opd.vercel.app/` and `https://medplus-backend-brkh.onrender.com`) and local Vite/Maven builds.

---

## 1. Baseline Findings (Pre-Optimization)

| Metric | Observed Baseline | Root Cause |
|---|---|---|
| Main JS Bundle (`index-*.js`) | `1,062.76 kB` (`307.51 kB` gzip) | All 7 pages + `jsPDF`/`html2canvas`/`canvg`/`dompurify` bundled eagerly |
| Total Initial JS Loaded | `1,441.69 kB` (`414.24 kB` gzip) | No route splitting or dynamic PDF import |
| Initial Homepage API Calls | `5` calls (`/agent/config`, `/doctors`, `/cities`, `/hospitals`, `/specialties`) | Unneeded `/agent/config` call + split metadata endpoints |
| Filter Change API Calls | `4` requests per click | Re-fetched all 4 doctor endpoints on every filter change |
| Live `/api/doctors` Latency | `1,913 ms` | Uncached Supabase remote RTT + no HTTP compression |
| Live `/api/doctors/cities` Latency | `2,162 ms` | Uncached `SELECT DISTINCT` over remote DB pooler |
| Live `/api/doctors/hospitals` Latency | `2,263 ms` | Uncached `SELECT DISTINCT` over remote DB pooler |
| Appointment Mapping Queries | N+1 `doctorRepository.findById` loop | Missing batch lookup in `AppointmentService` |
| Unused Dependencies / Assets | `canvas-confetti`, `hero.png` (`13,057 B`), `MetricCard.jsx`, `icons.svg` | Leftover Vite template & unused packages |

---

## 2. Optimizations Implemented & Measured Results

1. **Single-Request Cached Directory Bootstrap (`GET /api/doctors/bootstrap`) + Client 60s Cache:**
   - Replaced 5 initial API calls with 1 cached call (`640 ms` measured live on Render after deploy, down from `769–2,263 ms` across 4 separate calls).
   - Eliminated repeated network requests on filter/sort/search changes (`0` backend requests when filtering cached data; 200ms debounced search).
2. **Route & PDF Lazy Loading (`React.lazy` + Dynamic `import('./pdfGenerator')`):**
   - Latest Vite build output (`vite build`, `dist/assets/`):
     - Entry chunk (`index-LMZWHvEU.js`): `82.07 kB` (`19.69 kB` gzip) — down from `1,062.76 kB` (`307.51 kB` gzip).
     - Vendor & UI chunks loaded on initial route (`react-vendor`, `supabase-vendor`, `createLucideIcon`, `rolldown-runtime`, `index`): `570.26 kB` (`164.09 kB` gzip) + `11.89 kB` CSS (`3.22 kB` gzip).
     - Lazy-loaded role/panel chunks: `PatientPanel` (`2.77 kB`), `DoctorPanel` (`8.26 kB`), `AiHealthAssistant` (`8.90 kB`), `Login` (`10.59 kB`), `HospitalPanel` (`14.51 kB`), `AdminPanel` (`23.81 kB`).
     - `pdfGenerator` (`8.72 kB`) + `pdf-vendor` (`780.01 kB`, `235.99 kB` gzip) are only fetched when a user clicks **Download PDF Pass**.
3. **Database & Availability Query Efficiency:**
   - Batch doctor loading in `AppointmentService` eliminated N+1 queries.
   - Upcoming slot availability (`GET /api/appointments/availability`) queries strictly `findAllByDoctorIdAndAppointmentDateAndStatusNot(doctorId, date, "CANCELLED")` using the indexed `(doctor_id, appointment_date)` columns and returns `Cache-Control: no-store` so booked slots are always live from PostgreSQL.
