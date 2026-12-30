#!/usr/bin/env bash
# Android 32 位的 pw_gecos 与 pw_passwd 共用字段，协议结构独立保存，避免重复释放。
sed -i 's/fstring pw_gecos;/fstring wb_gecos;/' nsswitch/winbind_struct_protocol.h
sed -i '/free(pw->pw_gecos);/d; /pw->pw_gecos = strdup(p->pw_gecos);/,+3d' nsswitch/libwbclient/wbc_pwd.c
sed -i 's/pwd->pw_gecos/pwd->pw_name/g' nsswitch/libwbclient/wbc_sid.c source3/passdb/passdb.c
