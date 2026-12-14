# Kia Rio OBD AI (2014 1.6L Automatic)

Android OBD-II scanner app for a 2014 Kia Rio automatic, focused on transmission (TCM) diagnostics with an AI "second brain".

## What it does
- Connects to a **standard ELM327-compatible Bluetooth** OBD-II adapter (SPP).
- Scans generic + TCM codes (stored/pending/permanent, mode 03/07/0A), including a direct Kia/Hyundai TCM CAN query (7E1/7E9).
- Reads/clears codes (with confirmation).
- **Live monitor + graph:** polls RPM, speed, throttle, ATF temp (best-effort) and plots a rolling live graph for test drives.
- **Network topology (best-effort):** pings common Kia modules (PCM/TCM/ABS/EPS/BCM/Cluster/SRS/A/C) over CAN and maps OK vs NO RESPONSE to flag likely no-power/fuse/ground/wiring/dead-module areas (inference, not a physical wire test).
- Reads basic freeze-frame PIDs.
- AI analysis: combines codes + freeze frame + live data + topology + your symptom notes into ranked causes and step-by-step checks.
  - Works offline with built-in rules.
  - Optional cloud AI: paste a Gemini API key in the app (stored locally on device).

## Important: BlueDriver
**BlueDriver uses a proprietary Bluetooth protocol**, so this custom app cannot talk to a BlueDriver dongle. Use a standard ELM327-compatible Bluetooth adapter (or use BlueDriver's own app). The app warns if a BlueDriver is selected.

## Target
- Android head unit / phone (minSdk 26, target 35). Built for landscape touchscreen.

## Get the APK onto your head unit
1. **Build the APK** (pick one):
   - **GitHub Actions (easiest):** push this project to GitHub. The included workflow (`.github/workflows/build.yml`) builds a debug APK. Download it from Actions > Artifacts (`app-debug.apk`).
   - **Android Studio:** open the `kiario-obd` folder, let it sync, then *Build > Build APK(s)*.
   - **Command line:** install Android SDK + JDK 17, set `sdk.dir` in `local.properties`, then run `./gradlew assembleDebug` (or `gradle assembleDebug`).
2. **Copy to head unit:** USB drive, SD card, Google Drive, or Bluetooth/share the `app-debug.apk`.
3. **Install:** on the head unit enable “Install unknown apps” / “Unknown sources” for your file manager, then open the APK and install.
4. **Use:** pair the ELM327 in Android Bluetooth settings first (PIN usually 1234/0000). Open app > Refresh > select ELM327 > Connect > Scan TCM/PCM.

## Safety / disclaimer
- Use while parked with brake set. Do not clear codes before saving.
- Live PIDs marked `*` are best-effort Kia-specific PIDs; verify against service data.
- AI guidance is informational only and not a substitute for a qualified mechanic.

## Project layout
- `app/src/main/java/com/kiario/obd/obd/` - ELM327 Bluetooth + OBD/DTC parsing
- `app/src/main/java/com/kiario/obd/ai/` - AI/offline diagnostic advisor
- `app/src/main/java/com/kiario/obd/ui/` - Android UI
- `app/src/main/java/com/kiario/obd/data/` - models & session logging
