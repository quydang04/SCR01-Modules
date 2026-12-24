package com.scr01.utilities.root;

import com.scr01.utilities.root.CommandResultParcel;
import com.scr01.utilities.root.FileStatParcel;

interface IScr01RootApi {
    int getUid();
    String readSysNode(String path);
    boolean writeSysNode(String path, String value);
    CommandResultParcel execStructured(int cmdId, in String[] args, int timeoutMs);
    FileStatParcel statEntry(String path);
    List<FileStatParcel> listDir(String path);
    boolean chmod(String path, int mode);
    boolean chown(String path, int uid, int gid);
    boolean mkdirs(String path);
    boolean renamePath(String src, String dst);
    boolean deleteRecursive(String path);
    IBinder getFileSystemService();
}
