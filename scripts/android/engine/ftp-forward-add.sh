#!/system/bin/sh
set -- PREROUTING -i "$1" -d "$2" -p tcp --dport 21 -j DNAT --to-destination "$2:$3"
if iptables -t nat -C "$@" 2>/dev/null; then
    echo RULE_EXISTS
elif iptables -t nat -A "$@"; then
    echo RULE_ADDED
else
    echo RULE_FAILED
fi
