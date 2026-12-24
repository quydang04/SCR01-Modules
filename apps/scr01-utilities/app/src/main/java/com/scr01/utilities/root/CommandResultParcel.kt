package com.scr01.utilities.root

import android.os.Parcel
import android.os.Parcelable

data class CommandResultParcel(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean
) : Parcelable {
    val isSuccess: Boolean get() = exitCode == 0 && !timedOut

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeInt(exitCode)
        parcel.writeString(stdout)
        parcel.writeString(stderr)
        parcel.writeByte(if (timedOut) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<CommandResultParcel> {
        override fun createFromParcel(parcel: Parcel): CommandResultParcel = CommandResultParcel(
            exitCode = parcel.readInt(),
            stdout = parcel.readString().orEmpty(),
            stderr = parcel.readString().orEmpty(),
            timedOut = parcel.readByte() != 0.toByte()
        )

        override fun newArray(size: Int): Array<CommandResultParcel?> = arrayOfNulls(size)
    }
}
