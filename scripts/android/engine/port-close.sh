#!/system/bin/sh
iptables -D INPUT -i "$1" -d "$2" -p tcp --dport "$3" -j ACCEPT 2>/dev/null || true
