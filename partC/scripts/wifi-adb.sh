#!/usr/bin/env bash
# adb over Wi-Fi for the phone and the glasses: runs the script shared by all three projects
# (bonus_project/scripts/wifi-adb.sh).
exec "$(dirname "$0")/../../scripts/wifi-adb.sh" "$@"
