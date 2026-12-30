#!/usr/bin/env bash
# 在 Linux x86_64 上用 Android NDK 和上游源码构建单个架构。
set -euo pipefail
abi=${1:?请指定 armeabi-v7a、x86 或 x86_64}
repo=${2:?请指定 Android-for-arm64_elf 源码根目录}
src=$(realpath "$repo/samba")
out=$(cd "$(dirname "$0")" && pwd)
export BASE=$(mktemp -d)
echo "构建目录 $BASE"
cd "$BASE"
export NDK=${ANDROID_NDK_HOME:?请设置 Android NDK r29 路径}/toolchains/llvm/prebuilt/linux-x86_64
export PATH=$NDK/bin:/usr/bin:/bin
export SAMBA_PREFIX=$BASE/prefix JOBS=${JOBS:-8} PYTHONHASHSEED=1
export AR=llvm-ar RANLIB=llvm-ranlib STRIP=llvm-strip CC_FOR_BUILD=gcc MAKEINFO=true
export PKG_CONFIG_LIBDIR=$SAMBA_PREFIX/lib/pkgconfig PKG_CONFIG_PATH=$SAMBA_PREFIX/lib/pkgconfig
export CPPFLAGS="-I$SAMBA_PREFIX/include" LDFLAGS="-L$SAMBA_PREFIX/lib" CFLAGS="-O2 -fPIC"
asm=()
lfs=
case "$abi" in
    armeabi-v7a) target=armv7a-linux-androideabi; host=arm-linux-androideabi; runner=/usr/bin/qemu-arm ;;
    x86) target=i686-linux-android; host=$target; runner=/usr/bin/qemu-i386 ;;
    x86_64) target=x86_64-linux-android; host=$target; runner=/usr/bin/env ;;
    *) echo "不支持的架构 $abi" >&2; exit 1 ;;
esac
if [[ $abi != x86_64 ]]; then
    asm=(--disable-assembly)
    lfs=-D_FILE_OFFSET_BITS=64
fi
export CC=${target}28-clang
export TARGET_CC=$CC
for name in gmp-6.3.0.tar.xz nettle-4.0.tar.gz gnutls-3.8.13.tar.xz samba-4.25.1.tar.gz; do
    tar xf "$src/upstream-source/$name"
done
cp -r "$src/tools/samba_android" tools
sed -i 's/\r$//' tools/*.{sh,py}
chmod +x tools/pkg-config-static.sh
python3 tools/apply-patches.py samba-4.25.1
common=(--build=x86_64-pc-linux-gnu --host="$host" --prefix="$SAMBA_PREFIX" --enable-static --disable-shared)
cd "$BASE/gmp-6.3.0"
./configure "${common[@]}" "${asm[@]}" --with-pic
make -j"$JOBS" && make install
cd "$BASE/nettle-4.0"
./configure "${common[@]}" --disable-documentation --disable-openssl --with-pic
make -j"$JOBS" CC_FOR_BUILD=gcc && make install CC_FOR_BUILD=gcc
cd "$BASE/gnutls-3.8.13"
CXX=${target}28-clang++ ./configure "${common[@]}" --disable-cxx --disable-doc \
    --disable-maintainer-mode --disable-dependency-tracking --disable-nls \
    --disable-tools --disable-tests --disable-libdane --disable-openssl-compatibility \
    --without-p11-kit --without-tpm --without-zlib --without-brotli --without-zstd \
    --with-included-libtasn1 --with-included-unistring
make -j"$JOBS" CC_FOR_BUILD=gcc && make install CC_FOR_BUILD=gcc
cd "$BASE"
# 构建机运行 Heimdal 代码生成器，目标程序与配置探针使用静态 Bionic。
cat > hostcc <<'EOF'
#!/bin/bash
exec /usr/bin/gcc -D_GNU_SOURCE -D_SAMBA_HOSTCC_ "$@" -l:libbsd.so.0
EOF
cat > cc <<'EOF'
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
EOF
chmod +x hostcc cc
export CC=$BASE/cc PKG_CONFIG=$BASE/tools/pkg-config-static.sh
export CFLAGS="-Os $lfs -fPIE -ffunction-sections -fdata-sections"
export ANDROID_SYSROOT=$NDK/sysroot SAMBA_ANSWERS=$BASE/answers
cd "$BASE/samba-4.25.1"
sed -i 's@/data/adb/modules/smbdwebui/bin@/data/adb/transport/bin@g;s@/data/adb/smbdwebui/runtime/log@/data/local/tmp/transport_smb@g' dynconfig/dynconfig.c
if [[ $abi != x86_64 ]]; then source "$out/patch32.sh"; fi
# NDK 静态库提供这两个符号，API 28 的头文件未声明。
sed -i '/^#include "includes.h"/a extern int renameat2(int, const char*, int, const char*, unsigned);\nextern ssize_t copy_file_range(int, off64_t*, int, off64_t*, size_t, unsigned);' source3/modules/vfs_default.c
cat > "$SAMBA_PREFIX/lib/pkgconfig/zlib.pc" <<EOF
prefix=$ANDROID_SYSROOT/usr
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib/$host/28
includedir=\${prefix}/include

Name: zlib
Description: Android NDK zlib platform library
Version: 1.3
Libs: -L\${libdir} -lz
Cflags: -I\${includedir}
EOF
  ./configure \
    --cross-compile \
    --hostcc="$BASE/hostcc" \
    --cross-execute="$runner" \
    --cross-answers="$SAMBA_ANSWERS" \
    --without-ad-dc --without-ads --without-ldap --without-winbind \
    --without-ldb-lmdb \
    --without-acl-support --without-cluster-support --without-pam \
    --without-quotas --without-gpgme --without-regedit --disable-cups \
    --without-libunwind \
    --without-json \
    --without-libarchive \
    --disable-python \
    --bundled-libraries=ALL --with-static-modules='ALL,!vfs_snapper' --with-shared-modules='!vfs_snapper' \
    --nonshared-binary=client/smbclient,smbd/smbd,samba-dcerpcd,rpcd_classic,rpcd_lsad,rpcd_winreg
sed -i 's/#define HAVE_MEMSET_EXPLICIT 1/#undef HAVE_MEMSET_EXPLICIT/' bin/default/include/config.h
for prog in compile_et asn1_compile; do
    ln -sfn default/third_party/heimdal_build/$prog bin/$prog
done
python3 ./buildtools/bin/waf build --targets=smbd/smbd,compile_et,asn1_compile -j"$JOBS"
llvm-strip --strip-unneeded bin/default/source3/smbd/smbd -o "$BASE/smbd"
chmod +x "$BASE/smbd"
"$runner" "$BASE/smbd" -V
mkdir -p "$out/$abi"
install -m 755 "$BASE/smbd" "$out/$abi/smbd"
