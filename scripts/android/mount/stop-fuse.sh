#!/system/bin/sh

if [ "$#" -ne 1 ]; then
    exit 64
fi

umount "$1" 2>/dev/null || umount -l "$1" 2>/dev/null || true
