#!/system/bin/sh
for pf in "$1"/*.pid; do
    [ -f "$pf" ] && [ "$pf" != "$1/watchdog.pid" ] || continue
    pid=$(cat "$pf" 2>/dev/null)
    [ "$pid" -gt 1 ] 2>/dev/null && kill -HUP "$pid" 2>/dev/null || true
done
