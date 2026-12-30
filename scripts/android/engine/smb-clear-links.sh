#!/system/bin/sh
find "$1" -type l -delete 2>/dev/null || true
