#!/system/bin/sh
iface=$1
ip=$2
# 共享地址采用 /32 叠加，保留原有地址和默认路由。
if ip -4 addr show dev "$iface" | grep -Fq "inet $ip/"; then
    echo ADDRESS_EXISTS
elif ip addr add "$ip/32" dev "$iface"; then
    echo ADDRESS_ADDED
else
    echo ADDRESS_FAILED
fi
if ip route show table local "$ip/32" dev "$iface" 2>/dev/null | grep -q .; then
    echo ROUTE_EXISTS
elif ip route add local "$ip/32" dev "$iface" table local; then
    echo ROUTE_ADDED
else
    echo ROUTE_FAILED
fi
if [ "$3" = false ]; then
    sh "${0%/*}/port-open.sh" "$iface" "$ip" "$4"
fi
