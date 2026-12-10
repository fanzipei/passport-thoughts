[简体中文](README.zh_CN.md) · **English**

# Passport Thoughts for Android

Hold OK for one second while the screen is on to record, then release it to finish. Each recording lasts up to 30 seconds. The Android app uses MyLLM for transcription and organization and uses the research provider configured in `.env` for public background. It can merge a new recording into a matching thought. The phone sends only text, newlines, and checklist markers; Passport renders both connected and offline pages natively.

On Passport, Up and Down move between single-page summaries. Short OK opens the action menu. Select Pin or Unpin to change priority. Delete requires confirmation. The phone displays the longer note and its source links.

Passport turns off its display after 20 seconds of inactivity. On battery power, it can enter deep sleep after another 60 seconds of idle time. An active computer USB connection keeps the device available with its screen off. The first function-key press from a black screen wakes it. Release the key before pressing again.

Build with `tools/android_companion/build.ps1` and `tools/android_companion/build.ps1 -LocalProvisioning`. Run `python tools/android_companion/provision_model.py <adb-device>` with `MYLLM_API_KEY` in the calling environment to provision MyLLM and the research settings from `.env`. The provisioning process keeps credentials in app-private storage and installs `build/android-companion/Passport-Thoughts.apk`.

Use the matching Passport firmware. When pairing for the first time, enter the PIN shown on Passport. Under **Passport**, choose **Restore NFC launch** to write the launch record, including while Bluetooth is disconnected. Writing replaces the existing NDEF contents of the tag you touch. Once it is written, tap Passport with an unlocked phone to open the app. Wake Passport with a function key if it is in deep sleep and you want to reconnect.

After pairing, the app reconnects to the remembered Passport when opened. It backs up to 250 summaries in browsing order, including their reminder times. The Up and Down keys browse the last completed backup offline, including after a power cycle. The device can also queue eight recordings of up to 30 seconds each for the next connection.

The phone synchronizes the Passport clock and time zone over Bluetooth. The screen shows the local date and minute. New notes with an explicit reminder and an identifiable date and time can include up to three alarms. An afternoon with no hour uses 15:00. The reminder melody repeats for up to 30 seconds. Press any function key to stop it. For a device that loses power, reconnect to set its clock before relying on alarms.

The table in `partitions.thoughts.csv` adds `thought_text` from `0x4fa000` to `0x600000` and keeps the existing factory data partitions and audio queue. For an in-place upgrade, verify that the new region is unused on the target, then separately write the verified partition table at `0x8000` and app at `0x10000`.
