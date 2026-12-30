#!/system/bin/sh
dir=${0%/*}
sh "$dir/smb-stop.sh" "$1"
if [ -f "$1/cleanup.state" ]; then
    read -r iface ip port opened mdns_route mdns_rule fixed_route fixed_address < "$1/cleanup.state"
    if [ "$opened" = true ]; then sh "$dir/port-close.sh" "$iface" "$ip" "$port"; fi
    if [ "$mdns_route" = true ]; then sh "$dir/mdns-route-remove.sh" "$iface"; fi
    if [ "$mdns_rule" = true ]; then sh "$dir/mdns-rule-remove.sh" "$iface"; fi
    sh "$dir/fixed-cleanup.sh" "$iface" "$ip" "$port" false "$fixed_route" "$fixed_address"
fi
sh "$dir/smb-clear-links.sh" "$2"
sh "$dir/smb-clear-config.sh" "$1"
