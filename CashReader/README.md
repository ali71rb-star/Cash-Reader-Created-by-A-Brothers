# Cash Reader (Created by A Brothers)

Android app (Kotlin) that reads Pakistani currency notes (Rs 10, 20, 50, 100, 500, 1000, 5000) through the camera, announces the amount in a recorded voice (or TTS) and shows it on screen with a picture of the note.

## Build the APK on GitHub
1. Upload ALL files of this folder to a new GitHub repository (branch `main`), including the hidden `.github` folder.
2. Open the **Actions** tab -> **Build APK** (it also starts by itself on every push; or press *Run workflow*).
3. When it turns green, open the run and download the artifact **Cash-Reader-APK**. Unzip it and install `app-debug.apk`.

## Voices
Recorded voices live in `app/src/main/assets/voices/<VoiceName>/<amount>.wav` (10, 20, 50, 100, 500, 1000, 5000).
Add another folder (e.g. `Male`) with the same seven file names and it appears automatically under Settings > Select Voices.
The beep is `app/src/main/assets/beep.wav`; replace it with your own file of the same name.
