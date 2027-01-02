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
A='<boolean name="autolaag" value="true" />'; T='<boolean name="ovlaag" value="true" /><string name="ovdelen">TRAIN</string>'; F='<boolean name="fietslaag" value="true" /><string name="fietsdelen">VELO</string>'
ronde() { beeld "$@"; n=$((n+1)); [ -n "$(adb shell pidof $P)" ] || { weg=$((weg+1)); echo "WEG: $1"; adb logcat -b crash -d | tail -30 | cut -c1-200; adb logcat -b events -d | grep famomaps | grep -E "am_|wm_finish|wm_destroy" | tail -14 | cut -c1-200; adb logcat -b main,system -d | grep -iE "famomaps|lowmemory|lmkd|ActivityManager|libc " | grep -v SearchTarget | tail -25 | cut -c1-220; }; adb logcat -b crash -c; adb logcat -b events -c; }
n=0; weg=0
doe() { adb shell am broadcast -a famo.proef --es doe "$1" --es naam "$2" >/dev/null; sleep 5; adb logcat -d -s FamoWaak | tail -1 | cut -c40-220; }
adb shell settings put secure location_mode 3; adb emu geo fix 4.4400 51.2050 10 8 >/dev/null
W=35
beeld a-kaart "51.215;4.43;14" ''
for r in 1 2 3 4 5; do [ -n "$(adb shell pidof $P)" ] && break; echo "opnieuw starten"; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 30; done; foto a-kaart; adb logcat -b events -d | grep -c "am_anr.*famomaps"
adb emu geo fix 4.4400 51.2050 10 8 >/dev/null
W=4
doe niets begin
tik "Centreren op mijn locatie"; sleep 6; adb emu geo fix 4.4401 51.2051 10 8 >/dev/null; doe niets centreren
doe draai draaien; foto b-gedraaid
adb emu geo fix 4.4420 51.2062 10 8 >/dev/null; sleep 4; doe niets volgt-nog
tik "Noorden boven"; doe niets knop-N; foto c-noord
tik "Rijrichting boven"; doe niets knop-richting; foto d-richting
doe schuif schuiven
tik "Noorden boven"; doe niets N-weggeschoven
doe draai los-draaien
tik "Noorden boven"; doe niets N-terug
doe nav navigatie; sleep 6; doe niets nav-rijrichting; foto e-nav
doe draai nav-draaien; foto f-nav-gedraaid
tik "Noorden boven"; doe niets nav-noord; foto g-nav-noord
tik "Rijrichting boven"; doe niets nav-richting
doe schuif nav-schuiven
tik "Centreren op mijn locatie"; doe niets nav-centreren
doe stop gestopt; sleep 2; doe niets na-stop
# Nog eens, nu met een gekende positie
adb emu geo fix 4.4420 51.2062 10 8 >/dev/null
tik "Centreren op mijn locatie"; sleep 4; doe niets pos-centreren
doe draai pos-draaien
tik "Noorden boven"; doe niets pos-noord
tik "Rijrichting boven"; doe niets pos-richting
doe draai pos-draaien2
tik "Noorden boven"; doe niets pos-noord2; foto h-pos
echo "leeft: $(adb shell pidof $P)"; adb logcat -b crash -d | tail -20
