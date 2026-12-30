#!/system/bin/sh
if [ -f "$1/watchdog.pid" ]; then
    pid=$(cat "$1/watchdog.pid" 2>/dev/null)
    if [ "$pid" -gt 1 ] 2>/dev/null; then kill -TERM "$pid" 2>/dev/null || true; fi
    rm -f "$1/watchdog.pid"
fi
if [ "$2" != keep ]; then rm -f "$1/cleanup.state"; fi
