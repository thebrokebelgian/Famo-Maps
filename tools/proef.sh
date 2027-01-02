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
timeout 240 adb install -r -g app/build/outputs/apk/release/app-release.apk | tail -1
for _ in $(seq 40); do adb shell ping -c1 -W2 github.com >/dev/null 2>&1 && break; sleep 2; done; echo "netwerk $(date +%T)"
adb logcat -G 16M; adb logcat -c
versie() { adb shell dumpsys package $P | grep -m2 "versionCode\|versionName" | tr -d '\r' | xargs; }
foto() { timeout 20 adb exec-out screencap -p > /tmp/$1.png; python3 -m pip -q install pillow >/dev/null 2>&1; python3 - $1 <<'P'
import sys,base64,io
from PIL import Image
n=sys.argv[1]; i=Image.open(f'/tmp/{n}.png').convert('RGB'); i=i.resize((320,i.height*320//i.width)); b=io.BytesIO(); i.save(b,'JPEG',quality=55); s=base64.b64encode(b.getvalue()).decode()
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
echo "VOOR: $(versie)"
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 12; foto a-melding
W=10 tik Bijwerken; sleep 3; foto b-downloaden
W=60 tik Toelaten; sleep 3
adb shell appops set $P REQUEST_INSTALL_PACKAGES allow; adb shell input keyevent BACK; sleep 7; foto d-vraag
# Veeg de vraag van Android weg en roep ze opnieuw op.
adb shell input keyevent BACK; sleep 3; foto d2-geannuleerd
W=6 tik Bijwerken "Vraag opnieuw tonen"; sleep 6; foto d3-opnieuw
W=12 tik Update Install UPDATE INSTALL; sleep 2
for _ in $(seq 40); do V=$(versie); case "$V" in *versionName=0.9*) sleep 3;; *) break;; esac; done
echo "NA: $(versie)"; foto e-na; adb shell am start -W -n $P/.MainActivity | tail -3; sleep 8; foto f-open; echo "leeft: $(adb shell pidof $P)"
adb logcat -d | grep -E "PackageInstaller|INSTALL_|AndroidRuntime.*(FATAL|Exception)|FamoUpdate" | cut -c1-220 | tail -25
