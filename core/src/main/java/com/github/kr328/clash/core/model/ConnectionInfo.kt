package com.github.kr328.clash.core.model

import android.os.Parcel
import android.os.Parcelable
import com.github.kr328.clash.core.util.Parcelizer
import kotlinx.serialization.Serializable

@Serializable
data class ConnectionInfo(
    val id: String = "",
    val upload: Long = 0L,
    val download: Long = 0L,
    val start: Long = 0L,
    val network: String = "",
    val type: String = "",
    val sourceIP: String = "",
    val sourcePort: String = "",
    val destinationIP: String = "",
    val destinationPort: String = "",
    val host: String = "",
    val sniffHost: String = "",
    val process: String = "",
    val processPath: String = "",
    val uid: Long = 0L,
    val rule: String = "",
    val rulePayload: String = "",
    val chains: List<String> = emptyList(),
) : Parcelable {
    val displayHost: String
        get() = host.ifBlank { sniffHost.ifBlank { destinationIP } }

    val displayTarget: String
        get() = if (destinationPort.isNotBlank()) "$displayHost:$destinationPort" else displayHost

    val displayRule: String
        get() = if (rulePayload.isNotBlank()) "$rule($rulePayload)" else rule.ifBlank { "DIRECT" }

    val outboundNode: String
        get() = chains.firstOrNull().orEmpty().ifBlank { "DIRECT" }

    val packageKey: String
        get() = process.ifBlank { processPath.substringAfterLast('/').ifBlank { "System / Unknown" } }

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        Parcelizer.encodeToParcel(serializer(), parcel, this)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ConnectionInfo> {
        override fun createFromParcel(parcel: Parcel): ConnectionInfo =
            Parcelizer.decodeFromParcel(serializer(), parcel)

        override fun newArray(size: Int): Array<ConnectionInfo?> = arrayOfNulls(size)
    }
}
