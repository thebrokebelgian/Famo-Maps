#!/usr/bin/env bash
# Tijdelijk, zie .github/workflows/proef.yml
set -u
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
export ANDROID_AVD_HOME=$HOME/avd; mkdir -p "$ANDROID_AVD_HOME"
P=be.thebrokebelgian.famomaps
echo no | avdmanager create avd -n t -k "system-images;android-35;google_apis;x86_64" -d pixel_6 --force >/dev/null
sed -i "s/^disk.dataPartition.size.*/disk.dataPartition.size=3G/" "$ANDROID_AVD_HOME"/t.avd/config.ini; df -h / | tail -1
emulator -avd t -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -memory 4096 >/tmp/emu.log 2>&1 &
timeout 120 adb wait-for-device || { cat /tmp/emu.log; exit 1; }
for _ in $(seq 90); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
echo "opgestart: $(date +%T)"
adb() { timeout 60 "$ANDROID_HOME/platform-tools/adb" "$@"; }
adb shell settings put global window_animation_scale 0; adb shell settings put global hide_error_dialogs 1
timeout 240 "$ANDROID_HOME/platform-tools/adb" install -r app/build/outputs/apk/debug/app-debug.apk | tail -1
foto() { adb exec-out screencap -p > "/tmp/$1.png"; python3 -m pip -q install pillow >/dev/null 2>&1; python3 - "$1" <<'P'
import sys,base64,io
from PIL import Image
n=sys.argv[1]; i=Image.open(f'/tmp/{n}.png').convert('RGB'); i=i.resize((i.width*430//i.width,i.height*430//i.width)); b=io.BytesIO(); i.save(b,'JPEG',quality=60)
s=base64.b64encode(b.getvalue()).decode()
for k in range(0,len(s),4000): print(f'FOTO {n} {s[k:k+4000]}')
P
}
adb shell "run-as $P mkdir -p shared_prefs"
adb shell "run-as $P sh -c 'cat > shared_prefs/famo.xml'" < tools/proef.xml
for _ in $(seq 40); do adb shell ping -c1 -W2 tiles.openfreemap.org >/dev/null 2>&1 && break; sleep 2; done; echo "netwerk: $(date +%T)"
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 40; adb shell am force-stop $P
adb shell "run-as $P sh -c 'cat > shared_prefs/famo.xml'" < tools/proef.xml
adb logcat -G 16M; adb logcat -c
read -r W H < <(adb shell wm size | sed 's/.*: //; s/x/ /' | tr -d '\r')
tik() { adb shell input tap $(($1*W/430)) $(($2*H/955)); }
# begin <naam> <prefs-bestand>: start opnieuw met andere instellingen
begin() { adb shell am force-stop $P; adb shell "run-as $P sh -c 'cat > shared_prefs/famo.xml'" < "$1"; for _ in 1 2 3; do adb shell am start -W -n $P/.MainActivity | tr "\n" " " | sed "s/^/STAP start: /"; echo; sleep 22; V=$(adb shell pidof $P); [ -n "$V" ] && break; done; }
leeft() { [ -n "$V" ] && [ "$(adb shell pidof $P)" = "$V" ] && echo "STAP $1: in orde" || echo "STAP $1: GECRASHT"; }
sed 's/<map>/<map><boolean name="reviews" value="false" \/>/' tools/proef.xml > /tmp/zonder.xml
sed 's/<map>/<map><boolean name="driedee" value="true" \/>/' tools/proef.xml > /tmp/3d.xml
# tikop <tekst>: tik op wat er op het scherm zo heet
tikop() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | python3 -c '
import re,sys
t=sys.argv[1]; d=sys.stdin.read()
m=[x for x in re.findall(r"<node[^>]*>",d) if f"text=\"{t}\"" in x or f"content-desc=\"{t}\"" in x]
b=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",m[-1]) if m else None
print(*( ((int(b[1])+int(b[3]))//2,(int(b[2])+int(b[4]))//2) if b else ("0","0")))' "$1" > /tmp/plek; read -r X Y < /tmp/plek; [ "$X" = 0 ] && echo "STAP niet gevonden: $1" || adb shell input tap $X $Y; }
adb shell pm grant $P android.permission.ACCESS_FINE_LOCATION; adb shell pm grant $P android.permission.ACCESS_COARSE_LOCATION; adb shell pm grant $P android.permission.POST_NOTIFICATIONS
plaats() { for _ in 1 2 3; do adb emu geo fix "$1" "$2" >/dev/null; sleep 1; done; }
naar() { tik 215 85; sleep 3; adb shell input text "$1"; sleep 7; tik 215 165; sleep 6; tikop Route; }
sed 's/<map>/<map><string name="vervoer">CAR<\/string><boolean name="reviews" value="false" \/>/' tools/proef.xml > /tmp/auto.xml
sed 's/<map>/<map><string name="vervoer">TRANSIT<\/string><boolean name="reviews" value="false" \/>/' tools/proef.xml > /tmp/ov.xml
sed 's/<map>/<map><string name="ovdelen">LIVE<\/string><boolean name="ovlaag" value="true" \/><boolean name="reviews" value="false" \/>/' tools/proef.xml > /tmp/trein.xml
deel() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | python3 -c '
import re,sys
m=[x for x in re.findall(r"<node[^>]*>",sys.stdin.read()) if sys.argv[1] in x]
b=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",m[0]) if m else None
print(*( ((int(b[1])+int(b[3]))//2,(int(b[2])+int(b[4]))//2) if b else ("0","0")))' "$1" > /tmp/plek; read -r X Y < /tmp/plek; [ "$X" = 0 ] && echo "STAP niet gevonden: $1" || adb shell input tap $X $Y; }
adb shell pm grant $P android.permission.ACCESS_FINE_LOCATION; adb shell pm grant $P android.permission.ACCESS_COARSE_LOCATION; adb shell pm grant $P android.permission.POST_NOTIFICATIONS
plaats() { for _ in 1 2 3; do adb emu geo fix "$1" "$2" >/dev/null; sleep 1; done; }
sed 's/<map>/<map><string name="ovdelen">BUS<\/string><boolean name="ovlaag" value="true" \/><boolean name="reviews" value="false" \/>/; s/zaken" value="true"/zaken" value="false"/; s/51.0533258;3.7216806;17.6/51.2235;4.3945;14.6/' tools/proef.xml > /tmp/boot.xml
begin /tmp/boot.xml; foto kaart; leeft "kaart met steigers"
tik 215 85; sleep 3; adb shell input text sint-annaveer; sleep 8; foto zoek; tikop "Het Steen"; sleep 6; tikop Vertrektijden; sleep 6; foto bord; leeft "bord van het veer"
begin /tmp/boot.xml; tik 215 85; sleep 3; adb shell input text Lillo; sleep 8; tikop Lillo; sleep 6; tikop Vertrektijden; sleep 6; foto lillo; deel "Hemiksem"; sleep 5; foto afvaart; leeft "afvaart van de waterbus"
plaats 4.3997 51.2213; (for _ in $(seq 90); do "$ANDROID_HOME/platform-tools/adb" emu geo fix 4.3997 51.2213 >/dev/null; sleep 1; done) &
sed 's/<map>/<map><string name="vervoer">TRANSIT<\/string>/' /tmp/boot.xml > /tmp/bootreis.xml
begin /tmp/bootreis.xml; tik 215 85; sleep 3; adb shell input text Linkeroever; sleep 8; tikop Linkeroever; sleep 6; tikop Route; sleep 25; foto reis; leeft "reis met de boot"
adb logcat -d -v brief | grep -E "FamoSpoor|FamoRoute" | sed 's/^/STAP /' | head -20
echo "klaar: $(date +%T)"; echo "proces: $(adb shell pidof $P)"
echo "== crash"; adb logcat -b crash -d -v brief | tail -90
echo "== app"; adb logcat -d -v brief | grep -E "E/AndroidRuntime|famomaps|WebView|chromium" | grep -v "AppsFilter\|Cronet\|Verification\|ApkAssets\|PackageConfig" | tail -60
echo "== anr"; adb shell dumpsys dropbox --print data_app_anr 2>/dev/null | grep -A60 '"main" prio' | head -70
tail -5 /tmp/emu.log
exit 0
