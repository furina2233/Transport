#!/system/bin/sh
for pf in "$1"/*.pid; do
    [ -f "$pf" ] && [ "$pf" != "$1/watchdog.pid" ] || continue
    pid=$(cat "$pf" 2>/dev/null)
    if [ "$pid" -gt 1 ] 2>/dev/null && kill -0 "$pid" 2>/dev/null; then echo "$pid"; fi
done
