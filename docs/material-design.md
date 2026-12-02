# Native Material 3 interface

YiDream uses Google's official open-source Material Components for Android 1.12.0, already part of this app's dependencies. The Material 3 DayNight theme, native Material toolbar, buttons, outlined activation-code field, radio controls and Material alert dialogs provide a consistent Android interface. System `sans-serif` typography uses the device font; no proprietary Google Sans font or Google logo is bundled.

The top navigation retains the existing fixed tabs, horizontal swipe behavior, device-policy visibility and stable view IDs. Surface and content colors use a semantic light/dark palette. Compact dimensions and one-line tab labels support basic phones, while settings and account forms remain vertically scrollable.

The native Material Components Views library remains supported in maintenance mode. This change keeps the current stable dependency to preserve Android 8 compatibility and the existing device-owner/account controllers. It does not introduce a parallel Compose navigation or authentication system.

## v6.7 approved preview

The home screen now concentrates on the verified protection state and the last received MP3 or Qin profile. It has no installed-app launcher grid or duplicate navigation shortcuts. Available application and website sections remain in the top tabs and swipe sequence only when the device policy permits them.

The home update section lists only approved applications already installed on the device with a higher, verified catalogue version. A single explicit update action uses the existing package and certificate checks; it does not enable catalogue access or new installations when the app-store section is disabled.

The optional home-wallpaper mark uses an original circular YiDream seal with outlined Hebrew lettering. Its preview and explicit apply step affect only the system home wallpaper. Updating the APK never replaces the user's wallpaper automatically. Font attribution and SIL OFL 1.1 notices for Noto Serif Hebrew and Roboto are bundled in the app's open-source assets.

## Policy application diagnostics

Version 6.7.1 reports bounded failure categories, package/permission identifiers and app/Android versions using the guarded v3 policy-report endpoint. It includes the same effective security restrictions checked by Home. Reports contain no exception messages, stack traces, account details or credentials. Missing v3 capability alone permits an authenticated v2 fallback; authorization, validation and service errors never downgrade. Protection and permission refusals remain failures. The Home attention message explains the actual local security check without changing it.

## USB protection completion

Version 6.7.2 provides an explicit Home completion action for an approved, bound account after a successful USB import. It keeps the exact profile receipt readable until the administrator finishes, revalidates the online account and device binding, and then applies and checks the effective debugging and installation restrictions. An offline, rejected, changed-device, keyless or failed-import state cannot complete protection. System Google Play services are retained as infrastructure only; this does not allow Play Store or exempt ordinary video/file apps. The new Pixel Player package `com.theveloper.pixelplayer` joins the inherited MP3/Qin defaults alongside the existing package. Yuni is retained using the owner-provided temporary identifier `com.pixelmusickosher.player.debug`; no production identifier is inferred. `app.tfs.music` (24Six Music) also joins the baseline, while `app.tfs.prod` remains available. Nova Launcher (`com.teslacoilsw.launcher`) is allowed without becoming the default launcher or gaining a video exception.

## Remote application inventory

The phone reports a bounded current-user app inventory after applying the current policy. Reports contain only package, label and visibility/control flags, with a count and explicit truncation; they omit icons, app data, permissions, usage and contacts. The guarded device endpoint stores the latest snapshot privately and never substitutes it for the policy application result. The Suite reads it only through the existing live administrator/device ownership gate. Reopening a masked app uses the scoped app rule, remains pending until a new phone observation, and retains separate video controls and protected installation channels. Android-disabled apps are distinguished from apps hidden by YiDream.

## License

Material Components for Android is Copyright 2015 The Android Open Source Project and is licensed under Apache License 2.0. Its complete license is included in the distributed app at `assets/open-source/material-components-LICENSE.txt`.

- Source: https://github.com/material-components/material-components-android/tree/1.12.0
- License: https://github.com/material-components/material-components-android/blob/1.12.0/LICENSE
- Material 3 guidance: https://m3.material.io/

The interface remains branded as YiDream. It does not represent a Google product or affiliation.
