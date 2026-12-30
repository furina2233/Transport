#!/system/bin/sh
set -- INPUT -i "$1" -p udp --dport 5353 -j ACCEPT
if iptables -C "$@" 2>/dev/null; then
    echo RULE_EXISTS
elif iptables -I "$@"; then
    echo RULE_ADDED
else
    echo RULE_FAILED
fi
