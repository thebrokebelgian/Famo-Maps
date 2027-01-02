#!/usr/bin/env bash
set -u
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH" ANDROID_AVD_HOME=$HOME/avd; mkdir -p "$ANDROID_AVD_HOME"
P=be.thebrokebelgian.famomaps
echo no | avdmanager create avd -n t -k "system-images;android-35;google_apis;x86_64" -d pixel_6 --force >/dev/null
sed -i "s/^disk.dataPartition.size.*/disk.dataPartition.size=4G/" "$ANDROID_AVD_HOME"/t.avd/config.ini
emulator -avd t -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -memory 4096 >/tmp/emu.log 2>&1 &
timeout 120 adb wait-for-device || { cat /tmp/emu.log; exit 1; }
for _ in $(seq 90); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done; echo "opgestart $(date +%T) $(adb shell getprop ro.product.cpu.abilist)"
adb shell settings put global hide_error_dialogs 1
timeout 240 adb install -r -g app/build/outputs/apk/debug/app-debug.apk | tail -1
for _ in $(seq 40); do adb shell ping -c1 -W2 github.com >/dev/null 2>&1 && break; sleep 2; done; echo "netwerk $(date +%T)"
adb logcat -G 16M; adb logcat -c
versie() { adb shell dumpsys package $P | grep -m2 "versionCode\|versionName" | tr -d '\r' | xargs; }
foto() { timeout 20 adb exec-out screencap -p > /tmp/$1.png; python3 -m pip -q install pillow >/dev/null 2>&1; python3 - $1 <<'P'
import sys,base64,io
from PIL import Image
n=sys.argv[1]; i=Image.open(f'/tmp/{n}.png').convert('RGB'); i=i.resize((540,i.height*540//i.width)); b=io.BytesIO(); i.save(b,'JPEG',quality=62); s=base64.b64encode(b.getvalue()).decode()
for k in range(0,len(s),4000): print(f'FOTO {n} {s[k:k+4000]}')
P
}
# tik <tekst>...: wacht tot een van deze teksten op het scherm staat en tik erop
tik() { for _ in $(seq ${W:-15}); do timeout 20 adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; XY=$(adb shell cat /sdcard/u.xml 2>/dev/null | python3 -c '
import re,sys
d=sys.stdin.read()
for t in sys.argv[1:]:
    m=[x for x in re.findall(r"<node[^>]*>",d) if f"text=\"{t}\"" in x or f"content-desc=\"{t}\"" in x]
    if m:
        b=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",m[-1]); print((int(b[1])+int(b[3]))//2,(int(b[2])+int(b[4]))//2); break' "$@"); [ -n "$XY" ] && { adb shell input tap $XY; echo "getikt: $* ($(date +%T))"; return 0; }; sleep 2; done; echo "NIET GEVONDEN: $*"; return 1; }
# beeld <naam> <lat;lon;zoom> <extra voorkeuren>: start de app met deze kaart
beeld() { adb shell am force-stop $P; printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"beeld\">$2</string>$3</map>" > /tmp/famo.xml
  adb push /tmp/famo.xml /data/local/tmp/famo.xml >/dev/null; adb shell chmod 644 /data/local/tmp/famo.xml; adb shell "run-as $P sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/famo.xml > shared_prefs/famo.xml'"
  adb shell am start -W -n $P/.MainActivity >/dev/null; sleep ${W:-28}; foto $1; echo "$1 $(date +%T) leeft: $(adb shell pidof $P)"; }
A='<boolean name="autolaag" value="true" />'
W=45 beeld a-vlaanderen "51.05;4.35;9.3" "$A"
beeld b-antwerpen "51.215;4.43;12.2" "$A"
beeld c-randstad "52.05;4.75;9.3" "$A"
beeld d-utrecht "52.075;5.09;12.5" "$A"
beeld e-ruhr "51.45;7.0;9.3" "$A"
beeld f-donker "51.215;4.43;11" "$A<string name=\"thema\">DARK</string>"
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | grep -o 'content-desc="[^"]*"' | sort -u | head -20
tik Kaartlagen Lagen; sleep 4; foto g-lagen; adb shell input swipe 540 1900 540 700 400; sleep 3; foto h-lagen2
beeld i-treinen "51.18;4.30;11.3" '<boolean name="ovlaag" value="true" /><string name="ovdelen">TRAIN</string>'
sleep 25; foto j-treinen
adb logcat -d | grep -E "AndroidRuntime.*(FATAL|Exception|at be)|FamoVerkeer|FamoMaps|Roads|Verkeer|kB" | cut -c1-200 | tail -40
