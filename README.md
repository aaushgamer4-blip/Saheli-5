# Saheli Android Project (GitHub Actions ready)

Hindi/Hinglish voice assistant: Android speech recognition -> Gemini (`gemini-flash-latest`) -> ElevenLabs voice (or phone Hindi TTS), with a 3D animated avatar.

## What's new in v2
- **Background mode**: a foreground service keeps Saheli listening while you use other apps. A notification ("Band karo" button) and a small pink dot show she is active. Say "Saheli ..." to wake her; after that she keeps listening for 2 minutes without repeating the name. Say "Saheli band ho jao" to stop.
- **Phone control by voice** (local, no screen content leaves the phone):
  - open any installed app: "YouTube kholo", "व्हाट्सएप खोलो"
  - "YouTube par <kuch> chalao" (search inside YouTube), "<kuch> search karo" (Google)
  - back / home / recents / notifications / quick settings / lock / screenshot
  - scroll, swipe, next/previous reel or video, tap a visible button ("Subscribe dabao"), type in the focused box ("likho ...")
  - volume, mute, torch, music play/pause/next, Wi-Fi/Bluetooth settings, dial a spoken number, time/date/battery
- **Memory**: the last 100 exchanges are saved on the device and sent with each request, so Saheli remembers the whole conversation. "Yaad rakho ..." saves a permanent note; "kya yaad hai" reads notes back; "sab bhula do" clears everything.
- Fixed: single-exchange history bug, persona repeated in every message (now a system instruction), API key moved from URL to header, API keys no longer exposed to the web page, replies are written in Devanagari for better speech, empty notification-listener service removed.

## One-time setup on the phone (Settings button inside the app)
1. Accessibility -> turn on **Saheli Phone Control** (back/home, scroll, tap, type).
2. **Display over other apps** -> allow (Android only lets an app open other apps from the background with this).
3. Battery optimization -> set Saheli to "Unrestricted/Don't optimize" so the system doesn't kill it.
4. Allow microphone and notifications when asked.

## Build on GitHub (no local Android Studio required)
1. Upload the contents of this folder to the root of a GitHub repository.
2. Open **Actions** and run **Build Saheli APK**, or push a commit to `main` / `master`.
3. Wait for the workflow to finish with a green check.
4. Open that workflow run and download **Saheli-debug-apk** from Artifacts.

The workflow provisions JDK 17, Android SDK 35, and Gradle 8.9 on GitHub's runner. A Gradle Wrapper is not currently included; the workflow intentionally installs and invokes Gradle 8.9 directly. Pull requests also run the build. If Actions fails, open the failed run and share the first actual `What went wrong` / compiler error section rather than only the red check screenshot.

## Notes / limitations
- Android speech recognition may beep each time it restarts, and it can pause music/videos briefly while listening (OS behaviour).
- Calling a contact by name and sending messages are not implemented (needs extra permissions); a spoken phone number opens the dialer.
- Keep the Accessibility description honest on Play Store; Google reviews accessibility apps strictly.
- Three.js r160 loads from jsDelivr at runtime (MIT licence), so the avatar scene needs an internet connection on first load unless Three.js is bundled locally.
- **Avatar status:** the current `index.html` draws a procedural, stylized 3D face from Three.js primitives. It is not yet a photorealistic rigged Indian female digital-human model. A convincing real-human look and accurate Hindi lip-sync require a properly licensed rigged GLB/GLTF model with facial blendshapes (visemes), plus audio-timing data. Do not treat the current speaking-mouth animation as true audio-synchronised lip-sync.
- API keys are stored in app-private SharedPreferences; for production use a backend proxy.
