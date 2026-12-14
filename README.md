# Adaptive QPSK / DVB-S2 Baseband Research

Android application for analysis of externally acquired complex I/Q recordings. Touchscreen event collection, touch-pattern analysis, and synthetic signal generation are not part of this project.

## Implemented baseband stages
1. Complex RMS normalization (AGC-style normalization).
2. Adaptive normalized complex autocorrelation scan.
3. Root-raised-cosine matched filtering (roll-off 0.35).
4. Fractional Gardner symbol-timing recovery with linear interpolation and bounded timing loop.
5. Decision-directed QPSK Costas carrier/phase tracking.
6. QPSK hard-decision bit mapping.
7. MPEG-TS 188-byte sync search, multi-packet confirmation, transport-error indicator rejection, and resynchronization.
8. Android Media3 playback for an extracted transport stream.

## Input
The current app accepts a file of interleaved complex float32 samples in little-endian order: I0,Q0,I1,Q1,... . The sample rate must be at least twice the symbol rate.

## DVB-S2 status
This is a baseband research prototype, not yet a standards-complete DVB-S2 receiver. DVB-S2 PLHEADER/PLFRAME synchronization and decoding, PL scrambling, soft demapping, LDPC, BCH, BBFRAME/BBHEADER processing, BB descrambling, and service-table parsing are not implemented. Detecting 188-byte TS sync bytes is only packet alignment; it does not replace those FEC and framing stages. The application does not synthesize received RF data or infer broadcast content without observations.

## Build
GitHub Actions builds a debug APK on pushes to `touch-qpsk-project-fix` and on manual dispatch.
