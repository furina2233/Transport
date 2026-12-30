#!/system/bin/sh

exec ping -c 1 -W 1 "$1"
