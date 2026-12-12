#!/bin/sh
set -eu

apk=${1:?standard debug APK path is required}
logcat=api23-logcat.txt
trap 'adb logcat -d -v threadtime > "$logcat" || true' EXIT
package=com.weenas.castbay.debug
activity=com.weenas.castbay.debug/com.weenas.castbay.MainActivity

if [ ! -f "$apk" ]; then
  echo "Standard debug APK not found: $apk"
  find apk -type f -print
  exit 1
fi

printf 'Emulator ABI: '
adb shell getprop ro.product.cpu.abi
adb logcat -c

if ! install_output=$(adb install "$apk" 2>&1); then
  printf '%s\n' "$install_output"
  echo 'Failed to install the standard debug APK on API 23.'
  exit 1
fi
printf '%s\n' "$install_output"
case "$install_output" in
  *Success*) ;;
  *) echo 'adb install did not report Success.'; exit 1 ;;
esac

package_path=$(adb shell pm path "$package" 2>&1 | tr -d '\r')
case "$package_path" in
  package:*) ;;
  *) printf '%s\n' "$package_path"; echo 'Installed package was not found.'; exit 1 ;;
esac

start_output=$(adb shell am start -W -n "$activity" 2>&1) || {
  printf '%s\n' "$start_output"
  echo 'MainActivity failed to start.'
  exit 1
}
printf '%s\n' "$start_output"
printf '%s\n' "$start_output" | grep -Fq 'Status: ok' || {
  echo 'Activity Manager did not report a successful launch.'
  exit 1
}
sleep 8

adb logcat -d -v threadtime > "$logcat"
if grep -Eq 'FATAL EXCEPTION|Fatal signal [0-9]+' "$logcat"; then
  echo 'The API 23 emulator logged a fatal exception.'
  exit 1
fi

processes=$(adb shell ps 2>&1 | tr -d '\r')
printf '%s\n' "$processes" | grep -F "$package" >/dev/null || {
  printf '%s\n' "$processes"
  echo 'The CastBay process did not survive startup on API 23.'
  exit 1
}
echo 'API 23 startup smoke passed: package installed, MainActivity launched, process alive, no fatal exception.'
