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
begin() { adb shell am force-stop $P; adb shell "run-as $P sh -c 'cat > shared_prefs/famo.xml'" < "$1"; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 22; V=$(adb shell pidof $P); }
leeft() { [ "$(adb shell pidof $P)" = "$V" ] && echo "STAP $1: in orde" || echo "STAP $1: GECRASHT"; }
sed 's/<map>/<map><boolean name="reviews" value="false" \/>/' tools/proef.xml > /tmp/zonder.xml
sed 's/<map>/<map><boolean name="driedee" value="true" \/>/' tools/proef.xml > /tmp/3d.xml
begin /tmp/3d.xml; foto driedee; leeft "3D"
begin tools/proef.xml; tik 162 484; sleep 20; tik 745 447; tik 305 447; sleep 6; foto reviews; leeft "reviews"
begin tools/proef.xml; tik 81 257; sleep 15; foto spatie; leeft "naam met spaties"
begin tools/proef.xml; tik 215 85; sleep 3; adb shell input text Gent-Sint-Pieters; sleep 7; foto zoek; tik 215 165; sleep 6; foto station; tik 215 737; sleep 14; foto vertrek
adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*2/10)) 300; sleep 1; adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*2/10)) 200; sleep 2; foto vertrek2; leeft "vertrektijden"
echo "klaar: $(date +%T)"; echo "proces: $(adb shell pidof $P)"
echo "== crash"; adb logcat -b crash -d -v brief | tail -90
echo "== app"; adb logcat -d -v brief | grep -E "E/AndroidRuntime|famomaps|WebView|chromium" | grep -v "AppsFilter\|Cronet\|Verification\|ApkAssets\|PackageConfig" | tail -60
echo "== anr"; adb shell dumpsys dropbox --print data_app_anr 2>/dev/null | grep -A60 '"main" prio' | head -70
tail -5 /tmp/emu.log
exit 0
