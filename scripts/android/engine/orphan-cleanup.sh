#!/system/bin/sh
if [ -f "$1/cleanup.state" ] || ls "$1"/*.pid >/dev/null 2>&1; then
    dir=${0%/*}
    sh "$dir/watchdog-stop.sh" "$1" keep
    sh "$dir/exit-cleanup.sh" "$1" "$2"
    echo found
fi
