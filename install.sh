#!/bin/bash
# Установка на CT07: WRITE_SECURE_SETTINGS + права на звонки/журнал/контакты, вычеркнуть из «режима мыши»,
# назначить звонилкой по умолчанию (тогда Telecom показывает наш экран разговора), запустить.
# Откат: adb shell telecom set-default-dialer com.android.dialer
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
PKG=io.github.keyphone
if [ -z "${ANDROID_SERIAL:-}" ]; then
    ANDROID_SERIAL=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
    export ANDROID_SERIAL
fi
"$DIR/scripts/ct07-install.sh" "$DIR/build/app.apk" .PhoneActivity
for p in CALL_PHONE READ_CALL_LOG WRITE_CALL_LOG READ_CONTACTS READ_PHONE_STATE; do
    adb shell pm grant $PKG android.permission.$p
done
CUR=$(adb shell telecom get-default-dialer | tr -d '\r')
if [ "$CUR" != "$PKG" ]; then
    echo "• звонилка по умолчанию была: ${CUR:-<нет>}"
    adb shell telecom set-default-dialer $PKG
fi
echo "• звонилка по умолчанию: $(adb shell telecom get-default-dialer | tr -d '\r')"
adb shell am force-stop $PKG
adb shell am start -n $PKG/.PhoneActivity >/dev/null
echo "• права выданы, перезапущено"
