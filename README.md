# OneDial — Fast OnePlus-Style Dialer

A fast, clean, open-source Android dialer tailored for **OnePlus / OxygenOS** phones, built on top of [Fossify Phone](https://github.com/FossifyOrg/Phone) (GPL-3.0) and configured for both direct APK sideloading and **Google Play Store** publishing.

## Highlights
- **OnePlus OxygenOS Look & Feel**: Signature OnePlus Red (`#EB0028`) accents and launcher icon, OnePlus Green (`#00C853`) dialpad call & answer buttons, crisp typography, and full-screen incoming call UI.
- **Ultra-Fast T9 Search & Dialpad**: Instant contact matching, snappy 80ms DTMF response, haptic feedback, speed dial (1–9), and Recents as the default tab.
- **Dual-SIM Native Support**: Per-SIM call badges, quick SIM picker on long-press Call, and remember-SIM-per-contact.
- **Full In-Call Screen (3×2 OxygenOS Grid)**: Mute, Speaker/Bluetooth audio route picker, Keypad, Hold, Add Call, and **Record** with a live red `REC 00:00` indicator.
- **Google Play Store Ready**: Targets Android SDK 36, builds signed `.aab` bundles via GitHub Actions, uses zero AccessibilityService hacks, and includes a ready-to-host [`PRIVACY_POLICY.md`](PRIVACY_POLICY.md).

## 1. Build the APK & Play Store AAB in the Cloud (GitHub Actions)
No local JDK or Android SDK required:
1. Create a new GitHub repository and push this folder:
   ```powershell
   git remote set-url origin https://github.com/<your-username>/<your-repo>.git
   git add -A
   git commit -m "Customize OneDial for OnePlus and Play Store"
   git push -u origin main
   ```
2. Open the **Actions** tab on GitHub and click the **Build OneDial APK & Play Store AAB** workflow run.
3. Download from **Artifacts**:
   - `OneDial-OnePlus-Debug-APK` — install directly on your OnePlus right away!
   - `OneDial-Release-APK` — optimized release APK.
   - `OneDial-PlayStore-AAB` — Android App Bundle for Google Play Console.

## 2. Installing on Your OnePlus
1. Transfer and install the APK on your OnePlus phone.
2. Open **OneDial** and accept the prompt to set it as your **Default Phone app** (or go to *Settings → Apps → Default apps → Phone app → OneDial*).
3. Allow **Display over other apps** and **Full-screen notifications** when prompted so incoming calls wake the screen reliably on OxygenOS.

## 3. Publishing to Google Play Store
1. **Set your unique Application ID** in `gradle.properties` (`APP_ID=com.yourname.onedial`) if you want a custom reverse-domain package name.
2. **Generate a release keystore** (or use Play App Signing) and add these 4 secrets in your GitHub repo (*Settings → Secrets and variables → Actions*):
   - `KEYSTORE_BASE64` (base64-encoded `.jks` keystore file)
   - `SIGNING_STORE_PASSWORD`
   - `SIGNING_KEY_ALIAS`
   - `SIGNING_KEY_PASSWORD`
3. Re-run the GitHub Actions workflow and upload the signed `.aab` from `OneDial-PlayStore-AAB` to **Google Play Console**.
4. In Play Console **App content → Permissions declaration**, select **Default Phone Handler** as the core functionality justifying `READ_CALL_LOG` / `WRITE_CALL_LOG`, and link your hosted `PRIVACY_POLICY.md`.

## Note on OnePlus Call Recording
- OnePlus's built-in system call recorder (inside ODialer / `com.oplus.dialer`) uses Android's privileged system permission `CAPTURE_AUDIO_OUTPUT`, which Android does not expose to third-party Play Store apps.
- **OneDial** includes a Play-Store-compliant in-app **Record** button (`MediaRecorder` → `Recordings/OneDial/<Caller>_<timestamp>.m4a`) with no AccessibilityService hacks. On non-rooted Android 10+, it captures your voice clearly and works best for both sides on **Speakerphone** (or alongside a system-level recorder if rooted).
