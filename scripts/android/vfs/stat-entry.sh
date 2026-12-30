#!/system/bin/sh

if [ "$#" -ne 1 ]; then
    exit 64
fi

stat -c '%F|%s|%Y' "$1" 2>/dev/null
