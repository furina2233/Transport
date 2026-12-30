#!/system/bin/sh
# 参数按源和目标成对排列，空源表示虚拟目录。
while [ "$#" -ge 2 ]; do
    if [ -z "$1" ]; then
        mkdir -p "$2" && chmod 777 "$2" || exit 1
    else
        parent=${2%/*}
        mkdir -p "$parent" && chmod 777 "$parent" && ln -sfn "$1" "$2" || exit 1
    fi
    shift 2
done
