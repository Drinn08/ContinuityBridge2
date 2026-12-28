#!/bin/bash
# Лаунчер CatPix на планшетному емуляторі: головний екран, меню програм, перетягування значка на значок (папка), папка
app=com.ecosystem.continuity
mkdir -p catpix
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell settings put global hide_error_dialogs 1
adb shell settings put global animator_duration_scale 0.5
adb shell settings put global window_animation_scale 0.5
adb shell settings put global transition_animation_scale 0.5
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell am start -n $app/.MainActivity >/dev/null; sleep 6      # перший запуск вмикає лаунчер і створює папку даних
adb shell am force-stop $app

# Кілька програм, що є на емуляторі, кладемо на головний екран
pkgs=$(adb shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER | grep -o '[a-z][a-z0-9_.]*/' | tr -d '/' | sort -u | grep -v "^$app$" | head -12)
json="["; for p in $pkgs; do json="$json{&quot;t&quot;:&quot;a&quot;,&quot;p&quot;:&quot;$p&quot;},"; done; json="${json%,}]"
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"home\">$json</string><string name=\"desk\">off</string></map>" > launcher.xml
adb push launcher.xml /data/local/tmp/launcher.xml
adb shell "run-as $app sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/launcher.xml shared_prefs/launcher.xml'"

adb shell am start -n $app/.launcher.LauncherActivity; sleep 6
size=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${size%x*}; H=${size#*x}
shot() { adb exec-out screencap -p > catpix/$1.png; }
dump() { adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml catpix/$1.xml >/dev/null; }
shot 01-home; dump home
fail=0; note() { echo "$1" | tee -a catpix/result.txt; }

# Огляд вигляду: дашборд без дозволу, потім з дозволом, у двох орієнтаціях (запуск саме CatPix, не системного столу)
sleep 4; shot look-1-portrait-or-default
adb shell pm grant $app android.permission.READ_CALENDAR; adb shell am force-stop $app
adb shell am start -n $app/.launcher.LauncherActivity; sleep 7; shot look-2-calendar-granted
dump look-2; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0; sleep 5; shot look-3-rotated0
adb shell settings put system user_rotation 1; sleep 5; shot look-4-rotated1
adb shell settings put system user_rotation 0; sleep 2
adb shell am start -n $app/.launcher.LauncherActivity; sleep 4


# Жести: кожен перевіряємо справжнім дотиком (adb input), дерево екрана показує результат
y_of() { python3 - "$1" <<'P'
import re,sys
s=open(sys.argv[1],encoding='utf-8').read()
m=re.search(r'text="Пошук програм"[^>]*bounds="\[(\d+),(\d+)\]',s) or re.search(r'bounds="\[(\d+),(\d+)\]\[\d+,\d+\]"[^>]*text="Пошук програм"',s)
print(m.group(2) if m else -1)
P
}
EX=$((W*3/4)); EY=$((H*65/100))
# 1) Смик вгору з порожнього місця головного відкриває меню програм
adb shell input swipe $EX $EY $EX $((H/6)) 350; sleep 2; shot g1-swipe-up; dump g1
Y=$(y_of catpix/g1.xml); echo "search y=$Y" | tee -a catpix/result.txt
if [ "$Y" -ge 0 ] && [ "$Y" -lt "$H" ]; then note "PASS: смик вгору відкрив меню програм"; else note "FAIL: смик вгору не відкрив меню"; fail=1; fi
# 2) Смик вниз на початку списку закриває меню
adb shell input swipe $((W/2)) $((H*35/100)) $((W/2)) $((H*85/100)) 350; sleep 2; shot g2-swipe-down-drawer; dump g2
Y=$(y_of catpix/g2.xml)
if [ "$Y" -lt 0 ] || [ "$Y" -ge "$H" ]; then note "PASS: смик вниз закрив меню програм"; else note "FAIL: смик вниз не закрив меню"; fail=1; fi
# 3) Смик вниз на головному тягне шторку сповіщень
adb shell input swipe $EX $((H/4)) $EX $((H*85/100)) 350; sleep 2; shot g3-shade
adb shell cmd statusbar collapse; sleep 3
# 4) Довге утримання на порожньому місці відкриває меню головного екрана
adb shell input swipe $EX $EY $EX $EY 900; sleep 1.5; shot g4-longpress; dump g4
if grep -q 'Змінити шпалери' catpix/g4.xml; then note "PASS: довге утримання відкрило меню головного"; else note "FAIL: довге утримання без меню"; fail=1; fi
adb shell input keyevent BACK; sleep 1
# Режим «стіл»: вмикаємо вручну, дивимось знімок, Ctrl+Пробіл відкриває Пуск
sed 's#name="desk">off#name="desk">on#' launcher.xml > launcher-desk.xml
adb push launcher-desk.xml /data/local/tmp/launcher.xml
adb shell "run-as $app sh -c 'cp /data/local/tmp/launcher.xml shared_prefs/launcher.xml'"
adb shell am force-stop $app; adb shell am start -n $app/.launcher.LauncherActivity; sleep 7; shot d1-desk; dump d1
if grep -q 'text="Пошук"' catpix/d1.xml; then note "PASS: режим стіл показує панель завдань"; else note "FAIL: панелі завдань немає"; fail=1; fi
adb shell input keycombination 113 62; sleep 2; shot d2-start; dump d2
if grep -q 'Знайти програму' catpix/d2.xml; then note "PASS: Ctrl+Пробіл відкрив Пуск"; else note "FAIL: Ctrl+Пробіл не відкрив Пуск"; fail=1; fi

# Котик на острівці й у програмі: дозвіл поверх програм, служба острівця, відкрита програма, кадри раз на 2 с
adb shell appops set $app SYSTEM_ALERT_WINDOW allow
adb shell am force-stop $app; adb shell am start -n $app/.launcher.LauncherActivity >/dev/null; sleep 8
adb shell am start -a android.intent.action.DIAL >/dev/null; sleep 1
(adb shell screenrecord --time-limit 75 --size 1280x800 /sdcard/cat.mp4 &) ; sleep 2
mkdir -p catpix/cat
for i in $(seq -w 1 10); do adb exec-out screencap -p > catpix/cat/app-$i.png; sleep 6; done
sleep 8; adb pull /sdcard/cat.mp4 catpix/cat/cat.mp4 >/dev/null
ffmpeg -loglevel error -i catpix/cat/cat.mp4 -vf "fps=2,crop=iw:130:0:0,tile=1x30" -frames:v 3 catpix/cat/strip-%d.png || true
adb shell dumpsys window windows > catpix/cat/windows-full.txt; grep -i "continuity" catpix/cat/windows-full.txt > catpix/cat/windows.txt; adb shell dumpsys SurfaceFlinger --list | grep -i continuity >> catpix/cat/windows.txt; adb logcat -d -s AndroidRuntime:E System.err:W TabletOverlay:D | tail -30 >> catpix/cat/windows.txt
# Робочий стіл CatPix: котик на картці ПК
adb shell am start -n $app/.launcher.LauncherActivity; sleep 3
for i in $(seq -w 1 8); do adb exec-out screencap -p > catpix/cat/desk-$i.png; sleep 2; done
adb shell input keyevent BACK; adb shell input keycombination 113 9; sleep 2; shot d3-desk2
adb logcat -d -s CatPixGesture:D | tail -40 > catpix/gesture.txt
adb logcat -d -s AndroidRuntime:E | head -20 > catpix/crash.txt
if [ -s catpix/crash.txt ]; then note "FAIL: збій застосунку"; fail=1; fi
exit $fail
