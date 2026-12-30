#!/system/bin/sh

if [ "$#" -ne 7 ]; then
    exit 64
fi

rclone_bin="$1"
protocol="$2"
host="$3"
port="$4"
remote_path="$5"
remote_user="$6"
mount_dir="$7"
remote=":$protocol,host=$host,port=$port:$remote_path"

case "$protocol" in
    smb)
        set -- "$rclone_bin" mount "$remote"
        if [ -n "$remote_user" ]; then
            set -- "$@" --smb-user "$remote_user"
        fi
        ;;
    ftp)
        set -- "$rclone_bin" mount "$remote"
        if [ -n "$remote_user" ]; then
            set -- "$@" --ftp-user "$remote_user"
        fi
        ;;
    *)
        exit 2
        ;;
esac

mkdir -p "$mount_dir" || exit $?
set -- "$@" "$mount_dir" --vfs-cache-mode writes --allow-other
nohup "$@" </dev/null >/dev/null 2>&1 &
