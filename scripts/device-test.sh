#!/usr/bin/env bash
# Installiert App und Tests auf dem Emulator, führt sie aus und holt die Bildschirmfotos.
set -uo pipefail
ONLY=${ONLY:-}
APP=$(sed -n "s/^id=//p" app.properties | tr -d "\r")
RUN=$APP.test/androidx.test.runner.AndroidJUnitRunner
# Hängt der Startbildschirm des Emulators, soll das keine Tests verdecken.
adb shell settings put global hide_error_dialogs 1
adb shell settings put system time_12_24 24
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Ein eigenes MMS-Zentrum auf dem Rechner. Der Emulator erreicht ihn unter 10.0.2.2.
python3 scripts/mmsc.py 8090 > mmsc.txt 2>&1 &
MMSC=$!
adb root; sleep 3; adb wait-for-device
{
  echo "vorher enabledMMS: $(adb shell cmd phone cc get-value enabledMMS)"
  adb shell cmd phone cc set-value -p enabledMMS true
  # Der Server aus den Einstellungen der Test-SIM ist von hier nicht erreichbar, also zu uns umleiten.
  adb shell iptables -t nat -A OUTPUT -p tcp -d 10.128.0.0/9 --dport 80 -j DNAT --to-destination 10.0.2.2:8090
  adb shell iptables -t nat -L OUTPUT -n | grep DNAT
  echo "jetzt enabledMMS: $(adb shell cmd phone cc get-value enabledMMS)"
} 2>&1 | sed 's/^/MMSC /'
adb logcat -c
# Die Tests sagen über das Protokoll, welche SMS aus dem simulierten Netz kommen soll.
( adb logcat -v raw -s NFDCUE:I | while read -r cmd number text; do
    text=$(tr -d '\r' <<< "$text")
    [ "$cmd" = sms ] && echo "NET $number: $(adb emu sms send "$number" "$text" < /dev/null | tr -d '\r' | tr '\n' ' ')"
  done ) &
NET=$!
adb shell am instrument -w ${ONLY:+-e class com.xaytag.app.DeviceTest#$ONLY} $RUN | tee result.txt | sed 's/^/RESULT /'
kill $NET $MMSC 2>/dev/null
sed "s/^/MMSC /" mmsc.txt
adb logcat -b all -d | grep -E " MmsService *:" | grep -E "HTTP|Using APN|Exception|result" | tail -40 | sed "s/^/MMSC /"
mkdir -p shots
adb exec-out run-as $APP tar c -C files shots 2>/dev/null | tar x -C . || true
adb logcat -d -s AndroidRuntime:E NFD:E NFD:W > shots/log.txt
sed "s/^/RESULT LOG /" shots/log.txt | head -80
cp result.txt shots/
# Tempo mit 120 Gesprächen und 6000 Nachrichten, zum Vergleichen zwischen zwei Versionen.
adb shell am instrument -w -e seed yes -e class com.xaytag.app.PerfSeed $RUN > /dev/null
{
  for i in 1 2 3 4 5 6; do
    adb shell am force-stop $APP; sleep 1
    adb shell am start -W -n $APP/com.xaytag.app.MainActivity | tr -d '\r' | grep TotalTime
    sleep 3
  done
  measure() {
    adb shell dumpsys gfxinfo $APP reset > /dev/null
    for i in 1 2 3 4 5 6; do adb shell input swipe 500 $1 500 $2 150; sleep 1; done
    adb shell dumpsys gfxinfo $APP | tr -d '\r' | grep -E 'Total frames|Janky frames:|50th percentile|90th percentile' | head -4
  }
  measure 1800 500; adb exec-out screencap -p > shots/98-perf-list.png
  for i in 1 2 3 4 5 6 7; do adb shell input swipe 500 500 500 1800 100; done; sleep 1
  adb shell input tap 500 420; sleep 2
  measure 700 1600; adb exec-out screencap -p > shots/98-perf-talk.png
} | tee shots/perf.txt | sed 's/^/PERF /'
grep -q '^OK (' result.txt
