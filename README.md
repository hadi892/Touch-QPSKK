# Adaptive QPSK / DVB-S2 Baseband Research

Android application for adaptive analysis of externally acquired complex I/Q recordings. Touchscreen event collection, touch-pattern analysis, and synthetic signal generation are excluded.

## Implemented processing
1. Complex RMS normalization.
2. Adaptive normalized complex autocorrelation.
3. Root-raised-cosine matched filtering (roll-off 0.35).
4. Fractional Gardner symbol-timing recovery.
5. Differential, non-coherent DVB-S2 PLHEADER timing correlation using SOF and PLSC correlators (90-symbol header detection).
6. DVB-S2 PLSC differential demapping, PLS scrambler removal, RM(1,6) maximum-likelihood decoding, and MODCOD/FECFRAME/pilot/PLFRAME parameter parsing.
7. PLFRAME payload extraction using decoded slot/pilot layout, pilot-block removal, and complex Gold-code descrambling (Gold code 0 by default).
6. Decision-directed QPSK Costas carrier/phase tracking and hard decisions.
7. MPEG-TS 188-byte packet synchronization and resynchronization.
8. A separate DVB-S2 post-FEC BBFRAME processor: BBHEADER CRC/field validation, BB descrambling, SYNCD handling, TS packet reconstruction, and packet CRC reporting.
9. Soft QPSK LLR demapping with decision-directed carrier tracking.
10. DVB-S2 QC-LDPC decoding using the standard normal/short-frame parity address tables and layered normalized min-sum iterations (QPSK MODCOD 1–11).
11. Shortened BCH decoding over GF(2^16) normal frames and GF(2^14) short frames, including Berlekamp–Massey, Chien search, correction, and syndrome verification.
12. BBFRAME handoff, BBHEADER validation, BB descrambling, and MPEG-TS reconstruction.
13. Android Media3 playback for a recovered TS file.


## Android receiver application additions

The Android app also contains:
- A CSV-based Software ADC stage for calibration and quantization of already measured I/Q samples. It is not an RF detector or hardware ADC.
- GPS route logging and two explicitly separated spatial workflows: a model-driven plane-wave synthesizer that generates timestamped `field_value` and spatial I/Q from GPS geometry plus declared model parameters, and an optional least-squares fit for independent field observations. Model outputs are not RF measurements.
- Satellite/transponder profile data models (configuration metadata only; no tuner control).
- PAT/PMT service discovery from reconstructed 188-byte MPEG-TS packets.
- DVB EIT parsing for schedule/event metadata and local persistence of discovered services and EPG entries.
- A saved channel/EPG catalogue screen and Media3 TS playback.

### CSV formats

Measured I/Q input to the Software ADC uses:
`timestamp_nanos,i_raw,q_raw`

Spatial field measurements for the guided GPS workflow use:
`timestamp_nanos,field_value`

The DVB-S2 receiver workflow has a separate, strict temporal complex-baseband input:
`timestamp_nanos,i,q`

This file must contain at least 4096 measured complex samples. Each timestamp must identify the actual corresponding I/Q sample, be strictly increasing, and use one monotonic clock. The app calculates the sample rate from the timestamp intervals and rejects data with more than 1% maximum relative interval jitter. The configured sample rate must agree with the measured rate within 1%, and the measured sample rate must be at least twice the configured symbol rate. No samples are generated, interpolated, or upsampled to satisfy these checks.

The spatial-model I/Q produced from GPS geometry (whether generated directly from declared model parameters or fitted to field observations) is intentionally not accepted by the DVB-S2 decoder. It represents spatial quadratures, not a verified temporal baseband stream. Only the separate `timestamp_nanos,i,q` measurement file can enter the DVB-S2 processing chain.

`timestamp_nanos` must be captured on the same tablet with Android `SystemClock.elapsedRealtimeNanos()`. GPS route fixes use `Location.elapsedRealtimeNanos`, which shares that monotonic clock. Do not use Unix/wall-clock milliseconds or timestamps from an unsynchronized external clock. The app brackets each measurement timestamp with the surrounding GPS fixes and linearly interpolates latitude, longitude (using the shortest longitude wrap), and altitude. Measurements outside the route time range or inside GPS gaps wider than 3 seconds are rejected. The original measurement timestamp is preserved in the resulting observation.

The spatial reconstruction fits a spatial sinusoid to the supplied measured field values. Its I/Q outputs are spatial model quadratures, not automatically time-domain DVB-S2 baseband samples. The bridge to the DVB-S2 pipeline accepts only genuinely time-ordered, uniformly sampled observations matching the configured sample rate; it does not interpolate GPS fixes or manufacture missing samples.

### Automatic spatial-amplitude timestamp recording

The branch includes `SpatialAmplitudeCsvRecorder`. A connected amplitude provider passes each scalar spatial-wave amplitude sample to `recordAmplitude(value)`; the recorder captures `SystemClock.elapsedRealtimeNanos()` at acceptance time and writes one row to `timestamp_nanos,field_value`. It enforces finite amplitude values and strictly increasing monotonic timestamps, and flushes each row. `SpatialAmplitudeSource` defines the adapter contract for a real provider.

This recorder is a timestamped data writer, not a Ku-band sensor or RF detector. It does not calculate amplitude from GPS positions and does not create placeholder samples. The actual amplitude provider still has to supply measured amplitude samples before automatic capture can run end-to-end.

### Spatial sampling feasibility diagnostics

After fitting a GPS-tagged field dataset, the workflow reports the largest projected distance between consecutive observations, compares it with the spatial Nyquist limit `λ/2`, and compares the maximum available GPS horizontal-accuracy estimate with a conservative `λ/10` target. GPS accuracy is carried through the timestamp interpolation using the worse accuracy of the two bracketing fixes. If accuracy metadata is absent, the report says it is unknown rather than assuming it is good.

These checks do not repair the measurements or prove reception. They flag when a mathematically computed fit is not physically trustworthy. For Ku-band wavelengths around 2.5 cm, the corresponding spatial sampling limit is about 1.25 cm and the λ/10 accuracy target is about 2.5 mm; ordinary phone/tablet GPS generally cannot provide that spatial resolution. A failed check means the fitted A/φ should not be interpreted as reliable Ku-field estimates.

### GPS model-driven spatial wave synthesis

The guided workflow has a direct **GPS model-driven reconstruction** action; stage 2 does not require an external `field_value` CSV. It takes each recorded GPS fix and its monotonic `Location.elapsedRealtimeNanos`, converts positions to a local east/north/up frame relative to the first fix, and evaluates the declared plane-wave model:

`field_value[n] = A cos((2π/λ) u · (r[n] − r[0]) + φ)`

The model inputs are wavelength `λ`, azimuth, elevation, relative amplitude `A`, and reference phase `φ`. A and φ are explicit assumed model parameters, not quantities measured or inferred from GPS. The app creates one `timestamp_nanos,field_value` row per GPS fix and can export it as `gps-model-field-stage2.csv`. It also creates spatial quadratures `I[n]=A cos(θ[n])`, `Q[n]=A sin(θ[n])` in memory.

These values are model-generated spatial samples. GPS does not detect or measure Ku electromagnetic fields, and this calculation does not establish that a Ku wave was present. The spatial I/Q is not temporal DVB-S2 baseband and is not forwarded to the DVB-S2 decoder. A separately acquired, time-uniform complex-baseband capture remains necessary for actual DVB-S2 demodulation and MPEG-TS recovery. The optional measured-field CSV fit and the GPS-only geometry diagnostic remain separate analysis paths.

### GPS-coordinate plane-wave reconstruction

The guided GPS workflow exposes a plane-wave spatial fit in a local east/north/up tangent frame. The user supplies wavelength, azimuth (clockwise from true north), and elevation (above the horizon). For each GPS point, the app forms a local position vector r and projects it onto the selected unit wave vector u:

`s = u · r`

It then performs least-squares fitting of:

`E(r) = D + a cos(k s) + b sin(k s)`, `k = 2π / λ`

and derives `A = sqrt(a²+b²)`, `φ = atan2(b,a)`, `I = A cos(k s − φ)`, and `Q = A sin(k s − φ)`.

The GPS fixes provide the spatial coordinates (including altitude when available). The `field_value` column remains the observed field quantity needed to identify the wave amplitude and phase. A known or independently estimated wave-vector direction and wavelength are also required; a GPS track alone does not determine the unknown wave field or its direction. This local ENU projection is intended for compact tracks.

### Current scope and limitations

EPG support currently reads DVB EIT present/following and schedule table sections when they are present in the supplied transport stream. Descriptor text decoding is basic and not a complete implementation of every DVB character-set selector or descriptor. The local catalogue persists discovered service and event metadata on the device. Live RF tuning, Ku-band analog front-end, ADC hardware, continuous live transport-stream acquisition, scheduled live recording, and a complete DVB-S/S2/S2X receiver front-end are not provided by this software alone. Recording/scheduling needs a continuously available real input stream and is not represented as working without one.

## Input
The current receiver UI accepts interleaved complex float32 I/Q samples in little-endian order: I0,Q0,I1,Q1,... . Sample rate must be at least twice the symbol rate.

## DVB-S2 integration status
The PLHEADER detector reports timing candidates; a separate PLSC decoder now performs differential demapping, descrambling, Reed–Muller codeword search, and derives MODCOD, FECFRAME size, pilot count, and PLFRAME symbol length when the codeword passes its unique-decoding threshold. The PLFRAME extractor now removes the header and pilot blocks and descrambles the XFECFRAME symbol payload. It defaults to Gold code 0; MIS streams require the corresponding ISI/Gold-code selection. The BBFRAME processor accepts concatenated BCH-decoded BBFRAMEs and is a post-FEC stage; it is not fed by the current demapper/FEC path. The current QPSK path connects PLFRAME extraction to soft demapping, table-driven QC-LDPC decoding for QPSK MODCOD 1–11, shortened BCH correction, and BBFRAME/TS reconstruction. LDPC parity-syndrome convergence and BCH post-correction syndromes are checked before BBFRAME processing. Non-QPSK constellations and MIS/ISI-specific Gold-code selection are not implemented. The implementation is still a research-stage receiver and needs validation against independent DVB-S2 conformance vectors and real recorded RF/IQ captures before claiming standards conformance.

The implementation is a research receiver for recorded I/Q data. It does not synthesize received RF observations or create broadcast content in the absence of observations.

## Build
GitHub Actions builds a debug APK on pushes to `touch-qpsk-project-fix`, `gps-spatial-wave-dvbs2`, and `gps-route-to-dvbs2-player`, and on manual dispatch. The guided GPS-to-DVB-S2 workflow branch is therefore included in automatic APK builds. The uploaded artifact is named `Adaptive-QPSK-debug`.


## Guided GPS-to-DVB-S2 four-stage workflow

A dedicated Android screen is available from the main screen. It enforces this order:

1. **GPS route capture** — records Android GPS fixes and elapsed-realtime timestamps.
2. **Spatial wave and I/Q reconstruction** — joins independent field measurements to the captured route by monotonic `elapsedRealtimeNanos` timestamps and interpolates GPS position at each measurement time, fits the spatial sinusoid, and produces spatial I/Q. The measurement CSV schema is `timestamp_nanos,field_value`; timestamps must be captured with `SystemClock.elapsedRealtimeNanos()` on the same tablet. GPS positions are interpolated between bracketing fixes (maximum gap 3 seconds); exact timestamp equality is not required. GPS alone never supplies field amplitude or phase.
3. **DVB-S2 receiver chain** — accepts a separate measured temporal I/Q CSV (`timestamp_nanos,i,q`), not the spatial-model I/Q from stage 2. It validates sample count, monotonic timestamps, interval jitter, measured sample rate, and samples-per-symbol before processing.
4. **MPEG-TS playback** — launches the existing Media3 player only when stage 3 has actually produced a transport stream.

The ordinary Android GPS provider normally updates far below DVB-S2 baseband sampling rates. GPS-track-derived spatial model I/Q is therefore kept separate and cannot be passed to the DVB-S2 decoder. A real independently measured temporal complex-baseband stream meeting the receiver's timing/rate requirements is still necessary for DVB-S2 decoding and live reception.

No tests or simulations were run as requested; a successful GitHub Actions build is the only build verification to report if the workflow completes.


### Spatial track geometry and wave-direction identifiability

The measured-field workflow now evaluates the spatial rank of the GPS-tagged observation positions in a local east/north/up frame. It reports whether the observed track is effectively linear, planar, or three-dimensional. A linear track constrains only the spatial phase variation along that track; it cannot uniquely determine both azimuth and elevation of an unknown 3-D propagation vector. Planar coverage provides two independent spatial directions but can retain an out-of-plane ambiguity. Three-dimensional coverage is a necessary geometric condition for a general 3-D direction fit, not a guarantee of a valid estimate. The current workflow still uses the explicitly entered wavelength and direction for the sinusoidal fit; this diagnostic does not automatically infer them and does not manufacture measurements.


### Ku estimate uncertainty diagnostics

The automatic Ku spatial estimator reports grid quantization (half the wavelength and angular grid steps), the best-fit RMS normalized by the measured field standard deviation, the separation from the best distinct parameter basin, and the maximum reported horizontal GPS accuracy. It also reports the approximate GPS-induced phase uncertainty, (2\pi\sigma_{GPS}/\lambda). This is a conservative first-order position-error indicator; it does not include vertical-position error, field-sensor calibration error, field measurement noise, multipath, or model mismatch. Grid resolution is not a statistical confidence interval. No statistical confidence interval is claimed because a calibrated field-noise model is not yet available. The estimator output remains diagnostic and is not forwarded as DVB-S2 receiver input.


### Exploratory Ku multipath comparison

The workflow includes an optional two-component spatial model diagnostic. It fixes the best single-wave Ku estimate as the first component, searches a coarser Ku wavelength/direction grid for a distinct second component, then jointly refits DC and both sine/cosine coefficient pairs by least squares. The UI reports one-wave versus two-wave RMS, RMS reduction, the second component's fitted parameters, and a BIC-like score difference. At least 12 real timestamp-matched field observations are required.

This is exploratory model comparison, not proof of a physical reflection or second RF path. Searching many candidate directions and wavelengths creates selection bias, so the BIC-like value is not a calibrated statistical test. It assumes a two-plane-wave additive field model and does not model polarization, sensor response, coherent multipath dynamics, or calibrated measurement noise. The second component is not converted into receiver I/Q and is not passed to DVB-S2.
