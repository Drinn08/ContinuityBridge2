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
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"home\">$json</string></map>" > launcher.xml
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

# Меню програм: смик вгору від порожнього місця нижньої смужки (ліворуч від кнопок)
adb shell input swipe $((W/5)) $((H-230)) $((W/5)) $((H/5)) 400; sleep 2; shot 02-drawer; adb shell input keyevent BACK; sleep 2; shot 03-drawer-closed
adb shell cmd statusbar collapse

# Діагностика вводу: дотик по «Програми» і довге утримання значка
read px py < <(python3 - <<'P'
import re
s=open('catpix/home.xml',encoding='utf-8').read()
m=re.search(r'text="Програми"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',s)
if m:
    x1,y1,x2,y2=map(int,m.groups()); print((x1+x2)//2,(y1+y2)//2)
P
)
echo "pill $px $py" | tee -a catpix/result.txt
if [ -n "$px" ]; then adb shell input tap $px $py; sleep 2; shot 02b-after-tap-pill; adb shell input keyevent BACK; sleep 1.5; fi
adb shell input swipe 430 640 430 640 900; sleep 1.5; shot 02c-after-longpress; dump lp
if grep -q 'Прибрати з головного' catpix/lp.xml; then note "PASS: довге утримання показує меню"; else note "FAIL: довге утримання без меню"; fi
adb shell input keyevent BACK; sleep 1.5
# Два значки з головного: центри за підписами
python3 - <<'P' > catpix/cells.txt
import re
s=open('catpix/home.xml',encoding='utf-8').read()
out=[]
for m in re.finditer(r'text="([^"]+)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',s):
    t,x1,y1,x2,y2=m.groups(); x1,y1,x2,y2=map(int,(x1,y1,x2,y2))
    if y1>450 and y2<1300 and (x2-x1)<260 and t not in ('Телефон','Програми','Віджет'): out.append((t,(x1+x2)//2,(y1+y2)//2-20))
out.sort(key=lambda o:(o[2]//150,o[1]))
for o in out[:6]: print(*o[1:], o[0])
P
cat catpix/cells.txt
read ax ay an < <(sed -n 2p catpix/cells.txt); read bx by bn < <(sed -n 3p catpix/cells.txt)
if [ -n "$ax" ] && [ -n "$bx" ]; then
  # Довге утримання, потім перетягування на другий значок (синтетичні дотики з паузами)
  adb shell input motionevent DOWN $ax $ay; sleep 1
  for i in 1 2 3 4 5 6; do adb shell input motionevent MOVE $((ax+(bx-ax)*i/6)) $((ay+(by-ay)*i/6)); sleep 0.1; done
  shot 04-dragging
  adb shell input motionevent UP $bx $by; sleep 2; shot 05-after-drop; dump after
  if grep -q 'text="Папка"' catpix/after.xml; then note "PASS: перетягування створило папку"; else note "FAIL: після перетягування папки немає"; fail=1; fi
  # Відкрити папку
  read fx fy < <(python3 - <<'P'
import re
s=open('catpix/after.xml',encoding='utf-8').read()
m=re.search(r'text="Папка"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',s)
if m:
    x1,y1,x2,y2=map(int,m.groups()); print((x1+x2)//2,(y1+y2)//2-30)
P
)
  if [ -n "$fx" ]; then adb shell input tap $fx $fy; sleep 0.25; shot 06-folder-opening; sleep 2; shot 07-folder-open; adb shell input keyevent BACK; sleep 1.5; shot 08-folder-closed; fi
else
  note "FAIL: не знайшов двох значків на головному"; fail=1
fi
adb logcat -d -s AndroidRuntime:E | head -20 > catpix/crash.txt
if [ -s catpix/crash.txt ]; then note "FAIL: збій застосунку"; fail=1; fi
exit $fail
