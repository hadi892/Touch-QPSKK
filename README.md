# Touch-QPSK Detector

A small Android diagnostic app that displays actual touchscreen MotionEvent data delivered by Android.

## What it measures
- Touch event count and active pointer count
- X/Y coordinates in view pixels
- Android-reported pressure and contact-size values
- Time intervals between delivered touch events

## Scientific limitations
This app observes Android MotionEvent values only. These are not raw capacitive-controller measurements and do not expose the touchscreen controller's electrode signals. The app does not detect RF or Ku-band fields, does not acquire IQ samples, and does not demodulate QPSK or DVB-S2. It creates no simulated measurements or synthetic test data.

## Build
GitHub Actions builds a debug APK on pushes to `main` and on manual workflow dispatch. The artifact is named `Touch-QPSK-debug-apk`.
