# MedPlus Healthcare — Atomic Double-Booking Fix & Live Availability (`APPOINTMENT_DOUBLE_BOOKING_FIX.md`)

**Objective:** Prevent concurrent or duplicate OPD appointment bookings for the same doctor, date, and time slot while delivering live slot availability, clear `409 Conflict` recovery, and automatic slot release upon cancellation.

---

## 1. Root Cause Before Fix

1. **Static Hardcoded Slots on Frontend:** `BookingModal.jsx` displayed a fixed list (`TIME_SLOTS`) without checking the selected doctor's `availableDays`, `availableTimeSlots`, elapsed times in `Asia/Kolkata`, or already-booked slots.
2. **Non-Atomic Check-Then-Insert & Missing DB Uniqueness:** Without row-level locking or a database unique constraint on active `(doctor_id, appointment_date, time_slot)` tuples, concurrent requests could race past application checks and create overlapping confirmed bookings.
3. **JVM Timezone Mismatch:** `@FutureOrPresent` on the DTO used the server's JVM default timezone (UTC on cloud hosts) instead of `Asia/Kolkata`, risking false rejections or stale bookings around IST midnight.

---

## 2. Backend Architecture Implemented

1. **Live Availability Endpoint (`GET /api/appointments/availability?doctorId={id}&date={YYYY-MM-DD}`):**
   - Publicly accessible in `SecurityConfig` (`Cache-Control: no-store` in `AppointmentController`).
   - Uses `ScheduleSlotParser` to expand `doctor.availableDays` and `doctor.availableTimeSlots` into 30-minute intervals (`"10:00 AM"`, `"10:30 AM"`, ...).
   - Evaluates each slot against `Asia/Kolkata` current date/time and active (non-`CANCELLED`) appointments in `AppointmentRepository.findAllByDoctorIdAndAppointmentDateAndStatusNot`, tagging every slot as `AVAILABLE`, `BOOKED`, `PAST_TIME`, or `DOCTOR_OFF_DAY`.
2. **Atomic Concurrency Locking + Database Uniqueness:**
   - **Row-Level Lock:** `AppointmentService.bookAppointment` acquires a pessimistic write lock (`LockModeType.PESSIMISTIC_WRITE`) on the target doctor via `DoctorRepository.findByIdForUpdate(doctorId)` inside `@Transactional`, serializing competing bookings per specialist.
   - **Application Conflict Exception:** Throws `ConflictException` (mapped to HTTP `409 Conflict` in `GlobalExceptionHandler`) when the slot is already held by an active booking.
   - **Database Uniqueness Enforcement (`Appointment.activeSlotKey` + Migration `005_appointment_slot_uniqueness.sql`):**
     - `active_slot_key` is populated as `{doctorId}:{YYYY-MM-DD}:{NORMALIZED_SLOT}` on active appointments (`unique = true`) and cleared (`null`) when status transitions to `CANCELLED`.
     - PostgreSQL partial unique index (`supabase/migrations/005_appointment_slot_uniqueness.sql`, executed against live Supabase PostgreSQL) enforces uniqueness at the database layer even under external/multi-instance writes.
     - `GlobalExceptionHandler` catches `DataIntegrityViolationException` and returns HTTP `409 Conflict` instead of HTTP `500`.
3. **Timezone-Safe Validation & Cancellation Slot Release:**
   - Removed `@FutureOrPresent` from `AppointmentDtos` in favor of explicit `Asia/Kolkata` date/time and doctor OPD-day validation.
   - `cancelAppointment` and `updateStatus(..., "CANCELLED")` set `activeSlotKey = null`, immediately freeing the slot for subsequent bookings.

---

## 3. Frontend Integration (`DoctorProfileModal.jsx` & `BookingModal.jsx`)

- **Doctor Profile Preview (`DoctorProfileModal`):** Users can pick a date and inspect live open/booked/past slots before clicking into the booking modal with that date and slot pre-selected.
- **Live Booking Slot Grid (`BookingModal`):** Dynamically fetches `GET /api/appointments/availability` on doctor open and date change (`Cache-Control: no-cache`), renders `.slot-grid` / `.slot-btn` controls disabling unavailable slots, displays doctor off-day notices, and automatically refreshes availability if a `409 Conflict` occurs mid-submission.

---

## 4. Verification

- **`MedpulseConcurrencyAndBookingTests.java`** (`backend/src/test/java/com/medpulse/`):
  - 10 concurrent threads attempting to book the exact same doctor, date, and slot -> strictly **1** `201 Created` and **9** `409 Conflict`.
  - Different doctors booked at the exact same date and slot -> both succeed (`201 Created`).
  - Cancelling an active booking releases the slot for a fresh `201 Created` booking.
  - Past dates and doctor off-days are rejected with HTTP `400 Bad Request`.
- Executed live Supabase migration `005_appointment_slot_uniqueness.sql` (`Migration 005 complete: 6 statements`).
