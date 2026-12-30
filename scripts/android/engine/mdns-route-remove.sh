#!/system/bin/sh
ip route del 224.0.0.0/4 dev "$1" 2>/dev/null || true
