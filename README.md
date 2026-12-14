# Doc Reader for Rokid Glasses

A small app that runs on the glasses (YodaOS-Sprite, Android 12, 480x640) and reads TXT, PDF and Word (.docx) files.

## Build
- Android Studio: open this folder, Build > Build APK. Output: `app/build/outputs/apk/debug/app-debug.apk`
- GitHub: push this folder to a repository; the "Build APK" action produces the APK as a downloadable artifact.

## Use
1. Upload the APK to the glasses from the phone (Hi Rokid developer upload or an APK uploader app).
2. Open "Doc Reader" on the glasses. With the glasses on Wi-Fi it shows an address and a 4-digit PIN.
3. On the phone (same Wi-Fi, or glasses joined to the phone hotspot) open that address in the browser, enter the PIN, choose files.
4. On the glasses: swipe to move through the list, tap to open.
   Reading: swipe forward/back = next/previous page, tap = change text size, back = document list.

PDFs without a text layer (scans) are shown as zoomed page images instead of text.
The upload server only runs while the app is open. Files are kept in the app's own folder on the glasses.
