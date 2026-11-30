# Native Material 3 interface

YiDream uses Google's official open-source Material Components for Android 1.12.0, already part of this app's dependencies. The Material 3 DayNight theme, native Material toolbar, buttons, outlined activation-code field, radio controls and Material alert dialogs provide a consistent Android interface. System `sans-serif` typography uses the device font; no proprietary Google Sans font or Google logo is bundled.

The top navigation retains the existing fixed tabs, horizontal swipe behavior, device-policy visibility and stable view IDs. Surface and content colors use a semantic light/dark palette. Compact dimensions and one-line tab labels support basic phones, while settings and account forms remain vertically scrollable.

The native Material Components Views library remains supported in maintenance mode. This change keeps the current stable dependency to preserve Android 8 compatibility and the existing device-owner/account controllers. It does not introduce a parallel Compose navigation or authentication system.

## License

Material Components for Android is Copyright 2015 The Android Open Source Project and is licensed under Apache License 2.0. Its complete license is included in the distributed app at `assets/open-source/material-components-LICENSE.txt`.

- Source: https://github.com/material-components/material-components-android/tree/1.12.0
- License: https://github.com/material-components/material-components-android/blob/1.12.0/LICENSE
- Material 3 guidance: https://m3.material.io/

The interface remains branded as YiDream. It does not represent a Google product or affiliation.
