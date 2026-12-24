#!/bin/sh
# Installs the app with the tests, runs those that need an app, and removes it again. Usage: SIMULATOR=booted run.sh <app>
id=io.github.saifullah.nurani.kdor.tests
server_log=$(mktemp)

run() {
    xcrun simctl launch --console --terminate-running-process "$SIMULATOR" $id "--ktest_filter=$1" 2>&1
}

codesign --force --sign - "$1" && xcrun simctl install "$SIMULATOR" "$1" || exit 1
output=$(run '*BackgroundUrlSessionEngineTest*:*SystemDownloadNotifierTest*')

# The app ends in the middle of a download, and iOS starts it when the file is complete.
xcrun simctl spawn "$SIMULATOR" "$1/KdorTests" --server > "$server_log" &
until grep -q http "$server_log"; do sleep 0.1; done
export SIMCTL_CHILD_KDOR_TEST_SERVER=$(head -1 "$server_log")
output="$output
$(run '*RelaunchTest.step1*')"
marker="$(xcrun simctl get_app_container "$SIMULATOR" $id data)/Library/Application Support/woken by iOS"
for _ in $(seq 60); do
    [ -e "$marker" ] && break
    sleep 0.5
done
output="$output
$(run '*RelaunchTest.step2*')"

kill %1
rm "$server_log"
xcrun simctl uninstall "$SIMULATOR" $id

echo "$output"
# simctl does not tell us how the tests have ended.
echo "$output" | grep -q "OK \] .*RelaunchTest.step2" && ! echo "$output" | grep -q "\[  FAILED  \]"
