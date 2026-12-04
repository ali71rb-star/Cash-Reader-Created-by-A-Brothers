# Cash Reader Created by A Brothers

Android app (Kotlin, Android 8.0 and newer) that reads Pakistani currency notes (Rs 10, 20, 50, 100, 500, 1000, 5000) through the camera, announces the amount in a recorded voice (or TTS) and shows it on screen with a picture of the note.

## Build the APK on GitHub
1. Upload ALL files of this folder to a new GitHub repository (branch `main`), including the hidden `.github` folder and the `signing` folder.
2. Open the **Actions** tab -> **Build APK** (it also starts by itself on every push; or press *Run workflow*).
3. When it turns green, open the run and download the artifact **Cash-Reader-APK-arm64-v8a**, unzip it and install the single APK inside.
   - The normal build is for **64-bit** phones. For an old **32-bit** phone press *Run workflow* and choose `armeabi-v7a`.

The APK is signed with `signing/cashreader.jks`, so every new build installs over the previous one (no uninstall needed).

## Voices
Recorded voices live in `app/src/main/assets/voices/<VoiceName>/<amount>.wav` (10, 20, 50, 100, 500, 1000, 5000).
Add another folder (e.g. `Male`) with the same seven file names and it appears automatically under Settings > Select Voices (the included voice is "Fatima").
The beep is `app/src/main/assets/beep.wav`; replace it with your own file of the same name.

## TTS and language
Settings > Select TTS / Language: pick any TTS engine installed on the phone, then Urdu or English (announcements are spoken in that language when "TTS is Default" is ticked).

## Error log
About > tick "Error Log" to record errors and scan events. Copy / Share / Clear appear only while it is ticked.
