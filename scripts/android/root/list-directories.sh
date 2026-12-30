#!/system/bin/sh
flags=-1p
[ "$2" = true ] && flags=-1Ap
ls "$flags" "$1" 2>/dev/null
