#!/bin/bash
# Ставить застосунок на емулятор, проходить екрани і забирає знімки
app=com.ecosystem.continuity
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Повільний емулятор інколи закриває екран вікном "не відповідає"
adb shell settings put global hide_error_dialogs 1
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb logcat -c
adb shell am instrument -w $app.test/androidx.test.runner.AndroidJUnitRunner | tee test.log
adb root && adb wait-for-device
mkdir -p shots
adb pull /sdcard/Android/data/$app/files/shots/. shots/
grep -q '^OK (' test.log && exit 0
grep -E 'Error|Exception|at com.ecosystem' test.log | head -5 | sed 's/^/::error::/'
adb logcat -d -s AndroidRuntime:E | grep -E 'Exception|at com.ecosystem' | head -5 | sed 's/^/::error::/'
exit 1
