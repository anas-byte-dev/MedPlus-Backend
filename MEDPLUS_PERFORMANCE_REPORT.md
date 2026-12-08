# MedPlus Healthcare — Performance & Optimization Report

**Measurement Scope:** Live deployed baseline (`https://medplus-specialist-healthcare-and-opd.vercel.app/` and `https://medplus-backend-brkh.onrender.com`), local Vite production builds (`frontend/dist`), and Spring Boot / Maven test & package builds (`backend/`).  
*(Only directly observed measurements are reported below. Post-deploy live Render latency requires redeploying the updated backend and frontend.)*

---

## 1. Frontend Bundle Size Comparison (`vite build`)

### Before Optimization (Baseline)
Measured from `frontend/dist/assets` prior to code-splitting:
- `index-qNU3sk-Q.js`: **1,062.76 kB** (`307.51 kB` gzip)
- `html2canvas-CIuKTDz6.js`: **199.48 kB** (`46.77 kB` gzip)
- `index.es-BrPWJjNT.js` (`canvg`): **151.37 kB** (`48.88 kB` gzip)
- `purify.es-Bvo9QlJ8.js` (`dompurify`): **28.08 kB** (`11.08 kB` gzip)
- **Total JS bundle:** **1,441.69 kB** (`414.24 kB` gzip)
- **CSS (`index-CHep1Uux.css`):** **13.02 kB** (`3.38 kB` gzip)
- **Unused assets:** `src/assets/hero.png` (`13,057 bytes`), `react.svg`, `vite.svg`, `public/icons.svg`
- **Build time:** **3.25s**

### After Optimization
Measured from `vite build` after `React.lazy()` route splitting, dynamic `import('./pdfGenerator')`, Rollup/Rolldown manual chunks, and removing `canvas-confetti` + unused assets:
- **App Entry (`index-DGZAbzLr.js`):** **67.73 kB** (`16.85 kB` gzip) — **93.6% smaller entry chunk**
- **Vendor & Shared Chunks Loaded Upfront:**
  - `react-vendor-CyDUuctK.js`: **218.83 kB** (`68.25 kB` gzip)
  - `supabase-vendor-Bl13M3oS.js`: **214.17 kB** (`55.01 kB` gzip)
  - `createLucideIcon-C9pTQL7o.js`: **54.48 kB** (`20.72 kB` gzip)
  - `rolldown-runtime-hePW80VL.js`: **0.71 kB** (`0.42 kB` gzip)
- **Total JS Loaded on Initial Homepage Visit:** **555.92 kB** (`161.25 kB` gzip) — **61.4% smaller uncompressed**, **61.1% smaller gzipped**
- **CSS (`index-CBscsrnB.css`):** **10.68 kB** (`2.96 kB` gzip) — **18.0% smaller**
- **On-Demand Lazy Route Chunks (not downloaded until visited):**
  - `PatientPanel`: `2.96 kB` (`1.19 kB` gzip)
  - `AiHealthAssistant`: `8.86 kB` (`3.31 kB` gzip)
  - `DoctorPanel`: `9.60 kB` (`2.66 kB` gzip)
  - `Login`: `10.52 kB` (`3.10 kB` gzip)
  - `HospitalPanel`: `15.24 kB` (`3.85 kB` gzip)
  - `AdminPanel`: `23.81 kB` (`5.32 kB` gzip)
- **On-Demand Lazy PDF Chunks (downloaded only when clicking "Download PDF Pass"):**
  - `pdfGenerator`: `8.72 kB` (`3.06 kB` gzip)
  - `pdf-vendor` (`jsPDF` + `html2canvas` + `canvg` + `dompurify`): `780.01 kB` (`235.99 kB` gzip)
- **Build time:** **2.19s** (down from `3.25s`)

---

## 2. Network Requests & Data Fetching Optimization

| Flow | Before | After |
|---|---|---|
| **Homepage initial API calls** | `5` requests (`GET /api/agent/config`, `/api/doctors`, `/api/doctors/cities`, `/api/doctors/hospitals`, `/api/doctors/specialties`) | `1` request (`GET /api/doctors/bootstrap`, cached 60s client-side & `@Cacheable` server-side) |
| **Changing city / hospital / specialty filter** | `4` repeated API requests per filter change | `0` API requests (instant in-memory filtering on cached dataset) |
| **Search typing** | Only triggered on Enter / Apply, broken `?q=` param | `200ms` debounced filtering via `useDebounce`, plus backend `?q=` / `?query=` compatibility fixed |
| **Hospital panel load (`HospitalPanel.jsx`)** | `3` sequential `await` calls | `3` parallel calls via `Promise.all` |
| **Appointment list mapping (`AppointmentService`)** | N+1 `doctorRepository.findById()` loop when metadata missing | Batch `doctorRepository.findAllById()` lookup (1 query total) |

---

## 3. Live Deployment Baseline Measurements

Measured directly via `Invoke-WebRequest` against the live production URLs before redeploying our local changes:

| Endpoint | HTTP Status | Payload Size | Observed Latency |
|---|---|---|---|
| `https://medplus-specialist-healthcare-and-opd.vercel.app/` | `200` | `1,004 bytes` | `482 ms` |
| `https://medplus-backend-brkh.onrender.com/api/health` | `200` | — | `740 ms` |
| `https://medplus-backend-brkh.onrender.com/api/doctors` | `200` | `23,006 bytes` | `1,913 ms` |
| `https://medplus-backend-brkh.onrender.com/api/doctors/cities` | `200` | `31 bytes` | `2,162 ms` |
| `https://medplus-backend-brkh.onrender.com/api/doctors/hospitals` | `200` | `443 bytes` | `2,263 ms` |
| `https://medplus-backend-brkh.onrender.com/api/doctors/specialties` | `200` | `1,127 bytes` | `769 ms` |
| `https://medplus-backend-brkh.onrender.com/api/agent/config` | `200` | — | `390 ms` |

### Why Live Endpoints Were Slow & How It Was Addressed
1. Every page load and filter interaction fired 4 separate requests to Render → Supabase PostgreSQL (`ap-south-1` pooler), each paying `769–2,263 ms` of network RTT.
2. **Backend Fixes Implemented:**
   - Added Spring `@EnableCaching` with `ConcurrentMapCacheManager` (`doctorsAll`, `doctorCities`, `doctorHospitals`, `doctorSpecialties`, `doctorBootstrap`) and cache eviction on `createDoctor()`.
   - Added `GET /api/doctors/bootstrap` with `Cache-Control: max-age=60, public` to return doctors, cities, hospitals, specialties, and per-city counts in a single compressed response.
   - Enabled HTTP gzip compression (`server.compression.enabled=true`) in `application.yml`.
   - Added JPA `@Index` annotations on `Doctor` and `Appointment` and PostgreSQL indexes in `supabase/migrations/004_security_and_indexes.sql`.
3. **Live Post-Deploy Verification (Verified After Merging to `main`):**
   - `GET https://medplus-specialist-healthcare-and-opd.vercel.app/` → `200 OK`, serving new code-split entry bundle `assets/index-DGZAbzLr.js`.
   - `GET https://medplus-backend-brkh.onrender.com/api/health` → `200 OK`, `version: "2.6.0-CLINICAL"`, `database: "CONNECTED"` (no `dbUrl`/`dbUser` exposed).
   - `GET https://medplus-backend-brkh.onrender.com/api/doctors/bootstrap` (cached) → `200 OK`, `24,727 bytes` in **`640 ms`** (replacing 4 separate requests that previously took `769 ms` to `2,263 ms` each).

---

## 4. Verification Note on Browser Measurements

- Automated headless browser inspection via `chrome_devtools` could not connect because Chrome remote debugging (`DevToolsActivePort`) was unavailable in this environment.
- All build, lint, static analysis, live HTTP endpoint timings, and backend JUnit/MockMvc integration tests were executed directly and verified.
