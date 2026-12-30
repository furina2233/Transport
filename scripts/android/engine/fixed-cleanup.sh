#!/system/bin/sh
dir=${0%/*}
if [ "$4" = true ]; then sh "$dir/port-close.sh" "$1" "$2" "$3"; fi
if [ "$5" = true ]; then ip route del local "$2/32" dev "$1" table local 2>/dev/null || true; fi
if [ "$6" = true ]; then ip addr del "$2/32" dev "$1" 2>/dev/null || true; fi
