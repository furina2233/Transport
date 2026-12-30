#!/system/bin/sh

command -v rclone 2>/dev/null || ls /data/local/tmp/rclone /data/data/com.termux/files/usr/bin/rclone 2>/dev/null | head -n 1
