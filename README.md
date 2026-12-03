# Comics Reader (personal GoComics reader)

A small private Android app for reading your GoComics.com subscription on your phone.
It's for your own phone only. Don't publish it.

## How it works

- **Browse mode** shows the real gocomics.com in a WebView, with ads, footers and popups hidden.
  The top bar has My Comics, A–Z, Resume, Sign in and Account.
  - **Sign in**: tap *Sign in* and type your email and password on GoComics' own page.
    The app never sees or stores your password. The WebView keeps the site's cookies, so you
    stay signed in the same way a browser does (tick "remember me" on the site if it has one).
  - Tap any dated strip link and it opens in the reader. On a page that shows a strip without
    a date in its link (for example a comic's main page), tap **Read this comic**.
- **Reader mode** shows only the strip, sized to fill the screen width.
  - Pinch to zoom, drag to pan, **double-tap** to zoom in or back out.
  - **Swipe left/right** (when not zoomed in) or tap **Prev / Next** to change day.
  - Tap the **date** for a date picker. Tap the strip to hide or show the bars.
  - **Web** opens the full site page for the current strip (comments and so on).
    **‹ Comics** or the Back button returns to browsing.
  - **Resume** in browse mode reopens the last strip you read.

The reader loads the strip page with your session in a hidden WebView and shows the image that
page contains. It loads one page per strip you view and has no download or bulk features.

## Install on your phone

APK: `C:\Claude\GoComicsReader\ComicsReader-debug.apk` (rebuilt copy:
`app\build\outputs\apk\debug\app-debug.apk`).

### Option A: copy the file (no cable setup)
1. Copy `ComicsReader-debug.apk` to the phone (Google Drive, email it to yourself, or a USB
   file transfer into Downloads).
2. On the phone, open it from the Files app or Downloads.
3. If Android asks, allow **Install unknown apps** for the app you opened it from
   (Settings ▸ Apps ▸ Special app access ▸ Install unknown apps).
4. Play Protect may warn about an unknown developer: choose **More details ▸ Install anyway**.

### Option B: USB with adb
1. On the phone, turn on Developer options: Settings ▸ About phone ▸ tap **Build number** 7 times.
2. Settings ▸ System ▸ Developer options ▸ turn on **USB debugging**.
3. Plug in the phone and accept the "Allow USB debugging?" prompt.
4. On the PC:
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r C:\Claude\GoComicsReader\ComicsReader-debug.apk
   ```

## Rebuild after changes

```powershell
cd C:\Claude\GoComicsReader
$env:JAVA_HOME = "C:\Program Files\jdk-23.0.2"
.\gradlew.bat assembleDebug
```

The build uses Gradle 8.10.2, AGP 8.7.3, Kotlin 2.0.21 and compileSdk 35, and needs a JDK 17–23.
Android Studio's bundled JDK 25 is too new for this Gradle version. The Android SDK is in
`%LOCALAPPDATA%\Android\Sdk`, and `local.properties` points to it. You can also open the folder
in Android Studio; it may offer to upgrade Gradle/AGP, which is fine.

## If something breaks

GoComics can change its page markup. The selectors live at the top of
`app/src/main/java/com/personal/gocomicsreader/MainActivity.kt`:
- `EXTRACT_JS` finds the strip image (`img[class*="comic__image"]`), the prev/next links
  (`a[class*="controls__button_previous|next"]`), and the date (from the image's alt text).
- `CLEAN_CSS` hides clutter in browse mode.
- My Comics opens `gocomics.com/profile/<name>/comics`. The app asks for your profile name the
  first time (or right after you sign in) and keeps it on the phone. Long-press **My Comics** to
  change it.
