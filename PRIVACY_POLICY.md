# Privacy Policy for OneDial

**Effective Date:** December 2026

OneDial is an open-source, offline-first Android dialer and default phone handler app.

## 1. Data Collection & Sharing
- OneDial **does not collect, store, transmit, or sell** any personal data to external servers.
- All contacts, call history, speed dial entries, blocked numbers, and call recordings stay **100% on your device**.
- OneDial contains **no ads, no analytics SDKs, and no third-party trackers**.

## 2. Permissions Used
OneDial requests only the permissions required to operate as your Default Phone Handler:
- **Phone / Call Log (`CALL_PHONE`, `READ_PHONE_STATE`, `READ_CALL_LOG`, `WRITE_CALL_LOG`, `ANSWER_PHONE_CALLS`)**: Place, answer, manage, and display call history for phone calls, including Dual-SIM selection.
- **Contacts (`READ_CONTACTS`, `WRITE_CONTACTS`)**: Display caller ID, T9 dialpad search, favorites, and speed dial.
- **Microphone (`RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`)**: Manage in-call audio routing (earpiece, speaker, Bluetooth) and optional user-initiated local call recording saved to your device's `Recordings/OneDial` folder.
- **Notifications & Full-Screen Intent (`POST_NOTIFICATIONS`, `USE_FULL_SCREEN_INTENT`)**: Display incoming and ongoing call screens and notifications.

## 3. Data Deletion
You can clear call history or delete local recordings at any time directly on your device, or uninstall the app to remove all app preferences.

## 4. Open Source
OneDial is based on [Fossify Phone](https://github.com/FossifyOrg/Phone) and licensed under the GNU General Public License v3.0 (GPL-3.0).
