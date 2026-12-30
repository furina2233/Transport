#!/system/bin/sh
dir=${0%/*}
runtime=$1
root=$2
app=$3
shift 3
# 持久化清理参数，应用退出后由独立脚本按原始值读取。
umask 077
printf '%s\n' "$*" > "$runtime/cleanup.state" || exit 1
nohup sh "$dir/watchdog.sh" "$runtime" "$root" "$app" </dev/null >/dev/null 2>&1 &
echo "$!" > "$runtime/watchdog.pid"
