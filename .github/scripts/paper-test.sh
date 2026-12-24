#!/usr/bin/env bash
# Draws real prescription PDFs on the emulator (made-up content), checks them,
# and saves the pages as pictures in paper-pictures/.
set -uo pipefail
adb install -r "$(ls app-apk/*.apk | head -1)"
adb install -r "$(ls test-apk/*.apk | head -1)"
adb shell am instrument -w com.myclinic.app.test/androidx.test.runner.AndroidJUnitRunner | tee paper-test.txt
mkdir -p paper-pictures
for f in $(adb shell run-as com.myclinic.app ls files/paper-test | tr -d '\r'); do
  adb exec-out run-as com.myclinic.app cat "files/paper-test/$f" > "paper-pictures/$f"
done
adb uninstall com.myclinic.app.test
if ! grep -q "^OK (" paper-test.txt; then
  echo "::error::The prescription paper check failed on the emulator"
  exit 1
fi
