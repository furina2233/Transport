#!/system/bin/sh
awk -v port="$1" '$2 ~ (":" port "$") && $4 == "01" { c++ } END { print c+0 }' /proc/net/tcp /proc/net/tcp6 2>/dev/null
