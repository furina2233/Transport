#!/system/bin/sh

if [ "$#" -ne 1 ]; then
    exit 64
fi

ls -1Ap "$1" 2>/dev/null
