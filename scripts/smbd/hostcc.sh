#!/bin/bash
exec /usr/bin/gcc -D_GNU_SOURCE -D_SAMBA_HOSTCC_ "$@" -l:libbsd.so.0
