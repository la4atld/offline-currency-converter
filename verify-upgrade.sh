#!/usr/bin/env bash
set -eu
pkg=com.offlinecurrencyconverter.app
data=/data/user/0/$pkg
prefs=$data/files/datastore/currency_prefs.preferences_pb
quote=$data/no_backup/quote-GBP-JPY
adb root
adb wait-for-device
adb install old.apk
adb shell monkey -p "$pkg" 1 >/dev/null
for i in {1..60}; do adb shell test -s "$prefs" && break; sleep 1; done
adb shell test -s "$prefs"
adb shell am force-stop "$pkg"
# Populate a deterministic DataStore preference map for the old installation.
python3 - <<'PY2'
def blob(field, value):
    return bytes([field * 8 + 2, len(value)]) + value
def entry(key, value):
    return blob(1, blob(1, key.encode()) + blob(2, value))
data = b"".join(entry(key, blob(5, value.encode())) for key, value in
                [("source_currency", "GBP"), ("target_currency", "JPY"), ("amount", "37")])
open("/tmp/upgrade.preferences_pb", "wb").write(data + entry("sync_interval", bytes([32, 0])))
PY2
adb push /tmp/upgrade.preferences_pb /data/local/tmp/upgrade.preferences_pb
adb shell "cat /data/local/tmp/upgrade.preferences_pb > '$prefs'"
adb shell mkdir -p "$data/no_backup"
adb shell "printf '1700000000000\n%s' '{\"symbol\":\"GBP/JPY\",\"rate\":200,\"timestamp\":1700000000}' > '$quote'"
adb shell "chown \$(stat -c %u '$data'):\$(stat -c %g '$data') '$quote'"
adb shell sha256sum "$prefs" "$quote" > /tmp/before
adb install -r currency-converter-0.8.8.apk
adb shell sha256sum "$prefs" "$quote" > /tmp/after
diff -u /tmp/before /tmp/after
adb shell dumpsys package "$pkg" | grep -F 'versionName=0.8.8'
adb shell monkey -p "$pkg" 1 >/dev/null
sleep 4
adb shell pidof "$pkg"
