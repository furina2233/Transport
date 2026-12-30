#!/system/bin/sh
if ip route show 224.0.0.0/4 dev "$1" 2>/dev/null | grep -q .; then
    echo ROUTE_EXISTS
elif ip route add 224.0.0.0/4 dev "$1"; then
    echo ROUTE_ADDED
else
    echo ROUTE_FAILED
fi
