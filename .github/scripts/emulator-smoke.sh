#!/usr/bin/env bash
# Installs the APK on the running emulator, launches it with the TLS self-test and fails
# on a crash or a failed self-test. Results are surfaced as workflow annotations.
set -u
APK=$(ls apk/*.apk | head -1)
annotate() { # level title text
  python3 -c 'import sys; t=sys.argv[3][-3500:].replace("%","%25").replace("\r","").replace("\n","%0A"); print(f"::{sys.argv[1]} title={sys.argv[2]}::{t}")' "$@"
}
adb wait-for-device
adb shell getprop ro.build.version.release
if ! out=$(adb install -r "$APK" 2>&1); then annotate error "adb install" "$out"; exit 1; fi
echo "$out"
if echo "$out" | grep -q Failure; then annotate error "adb install" "$out"; exit 1; fi
adb logcat -c
adb shell am start -n com.localsend.nativeclient/.MainActivity --ez selftest_tls true
for i in $(seq 1 90); do
  sleep 2
  if adb logcat -d -s LSelfTest:* | grep -q "RESULT"; then break; fi
done
sleep 3
adb logcat -d > logcat.txt
grep -E "LSelfTest|AndroidRuntime|LocalSendEngine|DeviceIdentity|dalvikvm.*(VFY|Could not find)" logcat.txt | tail -150 > summary.txt
cat summary.txt
if grep -q "FATAL EXCEPTION" logcat.txt; then
  annotate error "App crashed on Android $(adb shell getprop ro.build.version.release | tr -d '\r')" "$(grep -A40 'FATAL EXCEPTION' logcat.txt | head -60)"
  exit 1
fi
if grep -q "RESULT OK" logcat.txt; then
  annotate notice "Android $(adb shell getprop ro.build.version.release | tr -d '\r') TLS self-test passed" "$(grep 'RESULT OK' logcat.txt | head -1)"
  exit 0
fi
annotate error "TLS self-test failed" "$(cat summary.txt)"
exit 1
