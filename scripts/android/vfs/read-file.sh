#!/system/bin/sh

if [ "$#" -ne 2 ]; then
    exit 64
fi

case "$2" in
    0)
        cat "$1" 2>/dev/null
        ;;
    ''|*[!0-9]*)
        exit 2
        ;;
    *)
        tail -c "+$2" "$1" 2>/dev/null
        ;;
esac
