#!/bin/bash
args=()
libs=()
link=yes
for arg; do
 case "$arg" in
 -c|-E|-S|-shared) link=no ;;
 -pie|-no-pie) continue ;;
 -lgnutls|*libgnutls.a) libs=(-lhogweed -lnettle -lgmp) ;;
 esac
 args+=("$arg")
done
if [[ $link = yes ]]; then args+=(-static -Wl,-Bstatic); args=("${args[@]/-Wl,-Bdynamic/-Wl,-Bstatic}"); else args=("${args[@]/-Wl,-Bstatic/-Wl,-Bdynamic}"); fi
exec "$TARGET_CC" -Qunused-arguments -I"$SAMBA_PREFIX/include" -L"$SAMBA_PREFIX/lib" "${args[@]}" "${libs[@]}"
