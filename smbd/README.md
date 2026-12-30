# Android 版 smbd

Transport 内嵌 ARM64 版本。其他 Android 设备按首选 ABI 下载下表中的独立程序，在设置页选择“添加文件”或“更换文件”并确认导入。下载后可使用 [SHA256SUMS](SHA256SUMS) 核对原始文件。程序需要 ROOT 权限。

| 设备 ABI | Samba 4.25.1 |
| --- | --- |
| armeabi-v7a | [ARM 32 位](armeabi-v7a/smbd) |
| x86 | [Intel 32 位](x86/smbd) |
| x86_64 | [Intel 64 位](x86_64/smbd) |

设备ABI为 armeabi_v8a 时，应用已内置，其文件在仓库中的位置为[arm64_v8a版本](app/src/main/jniLibs/arm64-v8a/libsmbd.so)。

## 源码与构建

[Android-for-arm64_elf 的 Samba 目录](https://github.com/YAWAsau/Android-for-arm64_elf/tree/cae112c72187027e7fa03cd44fbcf51042f07570/samba) 提供 Samba 4.25.1、GMP 6.3.0、Nettle 4.0 和 GnuTLS 3.8.13 的完整源码归档及 Android 补丁。各组件许可证见对应源码包中的 COPYING 和 LICENSE 文件。[构建脚本](../scripts/smbd/)包含 Transport 的路径配置、32 位适配和交叉编译参数。

构建环境为 Ubuntu 24.04 x86_64、Android NDK r29、API 28。需要 GCC、GNU Make、Python 3、Perl、libparse-yapp-perl、pkg-config、libbsd0、bison、flex、gawk、m4、gettext、intltool、autoconf、automake、libtool、gperf、texinfo、qemu-user 和 xz-utils。

将 ANDROID_NDK_HOME 指向已解压的 Linux 版 NDK 目录。在 Transport 仓库根目录执行以下命令。32 位 Bionic 要求进程 ID 不超过 65535，可在具备权限的独立 PID 命名空间中运行构建。

```bash
git clone https://github.com/YAWAsau/Android-for-arm64_elf.git ../samba-source
git -C ../samba-source checkout cae112c72187027e7fa03cd44fbcf51042f07570
for abi in armeabi-v7a x86 x86_64; do
    unshare -pf --mount-proc bash scripts/smbd/build.sh "$abi" ../samba-source
done
(cd smbd && sha256sum */smbd > SHA256SUMS)
```
