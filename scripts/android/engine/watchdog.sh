#!/system/bin/sh
while [ -d "/proc/$3" ]; do sleep 5; done
sh "${0%/*}/exit-cleanup.sh" "$1" "$2"
rm -f "$1/watchdog.pid"
