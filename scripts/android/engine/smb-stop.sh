#!/system/bin/sh
# 只向独立 smbd 守护进程发送 TERM，禁止向进程组发送信号。
for pf in "$1"/*.pid; do
    [ -f "$pf" ] && [ "$pf" != "$1/watchdog.pid" ] || continue
    pid=$(cat "$pf" 2>/dev/null)
    if [ "$pid" -gt 1 ] 2>/dev/null; then
        kill -TERM "$pid" 2>/dev/null || true
        found=1
    fi
    rm -f "$pf"
done
if [ "$found" = 1 ]; then sleep 0.2 2>/dev/null || sleep 1; fi
