# GPS spatial-wave DVB-S2 branch

This branch adds a GPS-indexed spatial reconstruction stage and connects its complex output to the existing DVB-S2 receiver pipeline.

## Seven-stage design

1. **GPS position/time:** Android GPS fixes provide timestamp, latitude, longitude, altitude and accuracy. They do not measure Ku field amplitude or phase.
2. **Spatial waveform reconstruction:** `GpsSpatialWaveReconstruction.reconstruct` accepts GPS-tagged, real electric-field measurements and reconstructs a band-limited spatial record using windowed-sinc interpolation. GPS coordinates alone are not field samples.
3. **Correlator / matched filter:** complex normalized correlation against a calibrated, measured reference.
4. **Hilbert transform:** FFT-based analytic-signal construction from the measured real field sequence.
5. **Carrier/timing recovery:** the existing `SignalPipeline` performs RRC filtering, Gardner timing recovery and QPSK carrier/Costas processing.
6. **DVB-S2:** existing PLHEADER, PLSC, PLFRAME, LDPC, BCH and BBFRAME decoders.
7. **MPEG-TS:** existing validated transport-stream extraction and Media3 playback path.

## Important implementation boundary

The tablet GPS receiver supplies position and time, not synchronized 10–12 GHz Ku electric-field samples. This repository currently has no supported Ku-band field-sampling hardware/API on the SM-X216B. Therefore the full-chain API deliberately requires `FieldObservation` values from a real measurement source and a calibrated matched-filter reference. It does not fabricate IQ, infer field amplitude/phase from coordinates, or claim that GPS-only data can produce live television.

Also, GPS-rate position fixes are generally far too sparse to sample DVB-S2 symbol dynamics. The full-chain method checks the declared sample-rate-to-symbol-rate ratio and spatial Nyquist condition; satisfying those mathematical checks does not itself establish that the tablet has a Ku measurement source.

No GPS permission is requested in this commit; this is a DSP/data-model foundation, not a claim that the tablet has a Ku receiver.
