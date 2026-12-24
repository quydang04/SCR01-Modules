package com.scr01.utilities.root

import android.os.Parcel
import android.os.Parcelable

data class FileStatParcel(
    val name: String,
    val path: String,
    val size: Long,
    val mode: Int,
    val uid: Int,
    val gid: Int,
    val mtimeSec: Long,
    val isDir: Boolean,
    val isSymlink: Boolean,
    val symlinkTarget: String
) : Parcelable {
    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(name)
        parcel.writeString(path)
        parcel.writeLong(size)
        parcel.writeInt(mode)
        parcel.writeInt(uid)
        parcel.writeInt(gid)
        parcel.writeLong(mtimeSec)
        parcel.writeByte(if (isDir) 1 else 0)
        parcel.writeByte(if (isSymlink) 1 else 0)
        parcel.writeString(symlinkTarget)
    }

    override fun describeContents(): Int = 0

    fun permissionsOctal(): String = String.format("%04o", mode and 0x0FFF)

    companion object CREATOR : Parcelable.Creator<FileStatParcel> {
        override fun createFromParcel(parcel: Parcel): FileStatParcel = FileStatParcel(
            name = parcel.readString().orEmpty(),
            path = parcel.readString().orEmpty(),
            size = parcel.readLong(),
            mode = parcel.readInt(),
            uid = parcel.readInt(),
            gid = parcel.readInt(),
            mtimeSec = parcel.readLong(),
            isDir = parcel.readByte() != 0.toByte(),
            isSymlink = parcel.readByte() != 0.toByte(),
            symlinkTarget = parcel.readString().orEmpty()
        )

        override fun newArray(size: Int): Array<FileStatParcel?> = arrayOfNulls(size)
    }
}
