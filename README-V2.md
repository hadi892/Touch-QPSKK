# Touch-QPSK — Blind Touch Pattern Discovery

Android application for the Samsung Galaxy Tab A9+ 5G (SM-X216B).

## Current implementation
- Captures actual Android MotionEvent records in a dedicated touch area.
- Preserves timestamps, X/Y coordinates, API pressure/size, pointer count, action, and historical samples when Android supplies them.
- Exports recorded observations to CSV.
- Performs blind statistical pattern discovery: feature normalization, multivariate event-index autocorrelation, folded-template estimation, and normalized matched-filter scoring.
- Persian right-to-left interface with large controls.

## Critical scientific limits
The lag is counted in Android-delivered event records. It is not an RF carrier period, touchscreen scan period, or calibrated sampling interval. Android MotionEvent is processed touch data, not raw capacitive electrode measurements. This app does not expose the controller's raw capacitance matrix, measure a 12 GHz field, or provide I/Q samples. A detected pattern is only a statistical pattern in touch events; it is not evidence of an external field or QPSK without independent validation against a known physical reference.

No synthetic RF data, fabricated measurements, or simulated reception are generated.

## Build
The GitHub Actions workflow on branch touch-qpsk-v2 builds a debug APK and uploads it as an artifact.


## Adaptive observer V1
- Adds an Android sensor observer screen, reading actual SensorEvent streams available on the device.
- Adds staged matched-filter analysis: environmental sensor channels, magnetic-field sensor, temporal changes, vector orientation features, and magnetic-vector magnitude patterns.
- Learns a candidate template from a discovery segment and evaluates it on a held-out segment; thresholds are adjusted from baseline dispersion.
- The magnetic-field sensor is not a Ku-band receiver; vector orientation is not RF carrier phase. This version is an observer/analysis foundation, not a DVB-S2 receiver and does not claim live-TV reception.
