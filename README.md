# FloatCalc Android (Standalone Tablet & Phone App)

FloatCalc runs **100% on-device** with zero API keys, zero cloud uploads, and zero AI Studio dependencies:
- **On-device Volume-Only OCR**: Google ML Kit Text Recognition (`com.google.mlkit:text-recognition`) locks strictly onto the Option Chain Strike + Call/Put Volume column strips at full screen resolution, recycles each frame before OCR, auto-pauses when the option chain leaves the screen, and ignores all other columns (`OI`, `LTP`, `Delta`, `IV`, `S-Rev`, OTPs, balances).
- **Volume Gain Stars**: Real-time Call (CE) & Put (PE) volume-gain tracker with clean `*** / ** / *` badges overlaid beside the digits over Chrome or broker apps.
- **Floating Overlay**: `WindowManager` overlay toolbar (`Draw`, `Write`, `Erase`, `Interact`, `Rec/Pause/Stop`, `Live`, `Stars`, `Undo/Redo`, `Clear All`, `Gear Settings`, separate 8-colour palettes).
- **Local Persistence**: `SharedPreferences` + local `Room` database stored strictly on your phone/tablet.

## Build on GitHub (Signed Release + Debug APK)
1. Push this directory to a GitHub repository.
2. GitHub Actions automatically builds `app-debug.apk` on every push.
3. To also produce a **signed `app-release.apk`** in GitHub Actions, add repository secrets:
   - `KEYSTORE_BASE64`: `base64 -w 0 floatcalc-release.jks`
   - `FLOATCALC_KEYSTORE_PASSWORD`: your keystore password
   - `FLOATCALC_KEY_ALIAS`: your key alias
   - `FLOATCALC_KEY_PASSWORD`: your key password

## Build Locally in Android Studio
1. Copy `keystore.properties.example` to `keystore.properties` and fill in your keystore path/passwords (or use **Build → Generate Signed Bundle / APK**).
2. Run `./gradlew testDebugUnitTest assembleRelease` (or `assembleDebug`).
