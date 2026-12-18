package com.lff.transport.shizuku;

import android.os.ParcelFileDescriptor;

interface IShizukuFileService {
    void destroy() = 16777114;
    String execCommand(String command) = 1;
    List<String> listEntries(String path) = 2;
    String statEntry(String path) = 3;
    boolean mkdirs(String path) = 4;
    boolean deleteRecursively(String path) = 5;
    boolean renameTo(String fromPath, String toPath) = 6;
    ParcelFileDescriptor openFileRead(String path) = 7;
    ParcelFileDescriptor openFileWrite(String path, boolean append) = 8;
}
