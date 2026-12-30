#!/system/bin/sh

IFACE="$1"

if [ -n "$IFACE" ]; then
    IW_BIN=""
    if command -v iw >/dev/null 2>&1; then
        IW_BIN="iw"
    elif [ -x /vendor/bin/iw ]; then
        IW_BIN="/vendor/bin/iw"
    elif [ -x /system/bin/iw ]; then
        IW_BIN="/system/bin/iw"
    fi
    if [ -n "$IW_BIN" ]; then
        OUT=$("$IW_BIN" dev "$IFACE" station dump 2>/dev/null)
        if [ "$?" = "0" ]; then
            printf '%s\n' "$OUT" | grep -c '^Station '
            exit 0
        fi
    fi
fi

WIFI_DUMP=$(dumpsys wifi 2>/dev/null)
if [ -n "$WIFI_DUMP" ]; then
    printf '%s\n' "$WIFI_DUMP" | grep -c 'WifiClient{'
    exit 0
fi
echo "-1"
