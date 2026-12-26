# VisiFog v1.0.0

Fog / night road-vision Android app. One Drive screen, no settings panel, no tabs.

## Features
- Live rear camera (CameraX) with Light fog / Dense fog / Night / Off enhancement
  (contrast, brightness, saturation, haze colour correction) + Enhance slider.
- Hold Compare to see the original view.
- Real lane detection (classical CV on the live frame): lane lines are drawn only
  when markings are actually detected; sustained departure plays the deep-voice
  warning with police siren ("Warning: Lane departure detected", x3).
- Vehicle / person alerts: on-device SSD MobileNet COCO model (TensorFlow Lite,
  bundled, offline) with boxes, rough distance, deep shouting warnings x3.
- Speed + direction from GPS (satellite GPS works without network).
- Visibility estimate from frame contrast; slow-down hint at speed.
- Trip recording (HD video to Movies/VisiFog) with REC timer, distance, speed.
- Photo capture with enhancement applied, saved to Pictures/VisiFog.
- Fullscreen dashboard mode. Back goes to the previous state first
  (fullscreen -> normal, recording -> stop, double-back to exit).
- Highest panel refresh rate requested (120 Hz where supported).
- Full English UI, colourful iPhone-style spatial glass.

## Safety
Passenger / dashboard-mounted phone only. The driver must not watch the screen.
Enhancement cannot invent what the camera cannot see; it is not a thermal or
fog-penetrating camera and does not replace fog lights, slow speed or distance.

## Known limitations
- Enhancement is a colour-matrix pipeline, not true dehazing AI.
- Lane detection needs visible road markings; in dense fog / unmarked roads it
  reports "Lane not detected" instead of guessing.
- Object distance is a rough size-based estimate.
- Recorded video is the raw camera feed (enhancement/overlays are not burned in).
- Debug APK; release signing needed before Play Store.
