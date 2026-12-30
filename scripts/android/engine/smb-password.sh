#!/system/bin/sh
umask 077
cat "$2" > "$1" && chmod 600 "$1"
