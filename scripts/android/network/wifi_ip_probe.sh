#!/system/bin/sh

IP="$1"
IFACE="$2"

if ping -I "$IFACE" -c 1 -W 2 "$IP" >/dev/null 2>&1; then
    echo REPLY
else
    NEIGHBOR=$(ip neigh show to "$IP" dev "$IFACE")
    case "$NEIGHBOR" in
        *INCOMPLETE*)
            sleep 2
            ip neigh show to "$IP" dev "$IFACE"
            ;;
        *)
            echo "$NEIGHBOR"
            ;;
    esac
fi
