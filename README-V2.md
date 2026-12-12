# Touch-QPSK Detector V2

This branch adds an Android touch-event measurement and capability-reporting prototype.

## Included
- Real MotionEvent capture in a dedicated measurement area.
- Event-to-event timing statistics (average, standard deviation, min/max).
- API-reported pressure and size statistics.
- Historical MotionEvent sample capture where Android supplies history.
- InputDevice inventory and advertised motion ranges.
- CSV export to the app-specific external-files directory.
- Explicit capability report distinguishing Android touch events from raw controller/RF data.

## Scientific limits
This app does not access raw capacitive-controller measurements, does not measure a 12 GHz RF signal, and does not produce I/Q samples. It therefore cannot demodulate QPSK. Those capabilities require an independently validated physical measurement path and suitable hardware access.

Event intervals are not the touchscreen controller's scan rate or sample rate.

## Build
GitHub Actions builds a debug APK on pushes to touch-qpsk-v2 and on manual workflow dispatch.
