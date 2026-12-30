#!/system/bin/sh

IP="$1"

if ip route get "$IP" 2>/dev/null | grep -q '^local '; then
    echo "SELF"
else
    ip neigh flush to "$IP" 2>/dev/null || true
    if ping -c 1 -W 1 "$IP" >/dev/null 2>&1; then
        echo "IN_USE"
    elif ip neigh show "$IP" 2>/dev/null | grep -Eq 'lladdr [0-9a-fA-F:]{17}.*(REACHABLE|DELAY|PERMANENT)'; then
        echo "IN_USE"
    fi
fi
