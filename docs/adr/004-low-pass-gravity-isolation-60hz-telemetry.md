# ADR-004: Low-Pass Gravity Isolation and Lifecycle-Gated 60Hz Telemetry

## Status
Accepted

## Context
During bridge deck or pier-cap inspections, engineers need instantaneous surface inclination readings alongside dynamic structural vibration estimation from live traffic loads. Sampling Android accelerometers continuously when backgrounded wastes battery, while computing signal filters or allocating Compose `Path` geometry inside draw passes causes UI frame drops.

## Decision
- Isolate hardware acquisition behind the `StructuralTelemetrySource` interface in `:strata-terminal-client:core-telemetry`, backed by `AndroidStructuralSensorManager` (`Sensor.TYPE_ACCELEROMETER`, `SensorManager.SENSOR_DELAY_GAME`) on Android and deterministic `SyntheticTelemetrySource` on Desktop/JVM tests.
- Register and collect the hardware `callbackFlow` strictly while the Android UI lifecycle is in `Lifecycle.State.STARTED` (`MainActivity`).
- Process raw acceleration samples inside `StructuralSignalProcessor` off the main thread (`flowOn(Dispatchers.Default).conflate()`):
  - Drop frames with `timestampNanos <= 0L` immediately to guard against post-wake HAL zero-timestamp glitches.
  - Apply an exponential low-pass filter (`ALPHA = 0.85f`) per axis to isolate Earth's gravity vector, subtracting gravity to obtain linear vibration acceleration magnitude.
  - Store recent samples in pre-allocated primitive `FloatArray`, `LongArray`, and `DoubleArray` circular ring buffers (`RING_BUFFER_CAPACITY = 120`) to avoid GC pressure during `3s` peak-window scans.
  - Render waveforms in `StrataCanvas.kt` using hoisted `Path` instances and `drawWithCache` grid layers.

## Consequences
- Inclination tare calibration and `3s` resonance burst attachments run smoothly at high refresh rates without main-thread allocations, and sensor listeners tear down automatically on background transitions.
- Frequency estimation tracks the dominant axis zero-crossing rate (capped at `120 Hz`); multi-harmonic modal spectrum analysis would require an explicit FFT stage in a future release.
