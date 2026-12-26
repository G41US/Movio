set -euo pipefail
adb install -t app/build/outputs/apk/debug/*.apk
adb install -t app/build/outputs/apk/androidTest/debug/*.apk
adb logcat -c
trap 'adb logcat -d -s MovieSmoke:I MovieTransport:I' EXIT
adb shell am instrument -w -r -e live yes -e class com.g41us.movio.NativeMovieSmokeTest com.g41us.movio.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/native-result
grep -F 'OK (1 test)' /tmp/native-result
