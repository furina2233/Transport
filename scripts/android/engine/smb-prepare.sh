#!/system/bin/sh
mkdir -p "$1/lock" "$1/state" "$1/cache" "$1/private" "$1/ncalrpc" "$2" || exit 1
chmod 755 "$1" "$1/ncalrpc" "$2"
