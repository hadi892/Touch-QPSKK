# Adaptive QPSK / DVB-S2 Signal Research

An Android signal-processing project focused on adaptive discovery and digital satellite-TV baseband processing. Touchscreen event collection and touch-pattern analysis have been removed.

## Pipeline
1. Adaptive search over complex I/Q samples for candidate correlation delays and channel signatures.
2. Complex correlator feature extraction.
3. Root-raised-cosine matched filtering, symbol timing phase selection, and decision-directed QPSK carrier/phase feedback.
4. QPSK hard-decision demodulation.
5. MPEG-TS 188-byte sync-packet alignment and extraction.
6. DVB-S2 PLFRAME, BCH and LDPC decoding, DVB-S2 PLFRAME/FEC and service parsing remain planned stages. An Android Media3 player is wired to play an extracted MPEG-TS file when a valid stream is available.

## Adaptive signature search and offline verification\nThe app includes a deterministic synthetic QPSK waveform generator with configurable phase/frequency impairment and noise, plus a normalized complex template-bank correlator that searches candidate signatures over delay and estimates phase. The in-app synthetic test exercises the DSP chain without asking for a live RF capture. Synthetic samples are test vectors only and do not contain satellite programming or live television.\n\n## Input format
Select a raw file containing interleaved complex float32 samples in little-endian order: I0,Q0,I1,Q1,... . Set sample rate and symbol rate; this prototype requires at least two samples per symbol.

## Status
This build implements baseband analysis (correlation, RRC filtering, timing-phase selection, Costas-loop QPSK decisions, and TS sync extraction). It is not yet a complete DVB-S2 receiver: standards-compliant PLFRAME synchronization, BCH/LDPC FEC, BBFRAME/BBHEADER processing, service tables, and reliable TV audio/video playback remain to be built. The app also requires an actual source of valid I/Q samples; it does not synthesize received RF data.

## Build
GitHub Actions builds the Android debug APK on pushes to `touch-qpsk-project-fix` and manual dispatches.
