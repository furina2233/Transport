#!/system/bin/sh
iptables -D INPUT -i "$1" -p udp --dport 5353 -j ACCEPT 2>/dev/null || true
