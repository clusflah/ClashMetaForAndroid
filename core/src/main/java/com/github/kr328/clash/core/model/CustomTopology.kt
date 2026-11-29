package com.github.kr328.clash.core.model

import android.os.Parcel
import android.os.Parcelable
import com.github.kr328.clash.core.util.Parcelizer
import kotlinx.serialization.Serializable

@Serializable
data class CustomNodeEntry(
    val id: String = "",
    val name: String = "",
    val type: String = "",
    val server: String = "",
    val port: Int = 0,
    val udp: Boolean = true,
    val tls: Boolean = false,
    val network: String = "",
    val enabled: Boolean = true,
    val sourceUri: String = "",
    val configJson: String = "{}",
    val createdAt: Long = 0L,
) : Parcelable {
    override fun writeToParcel(parcel: Parcel, flags: Int) {
        Parcelizer.encodeToParcel(serializer(), parcel, this)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<CustomNodeEntry> {
        override fun createFromParcel(parcel: Parcel): CustomNodeEntry =
            Parcelizer.decodeFromParcel(serializer(), parcel)

        override fun newArray(size: Int): Array<CustomNodeEntry?> = arrayOfNulls(size)
    }
}

@Serializable
data class ProxyChainEntry(
    val id: String = "",
    val name: String = "",
    val frontNode: String = "",
    val landingNode: String = "",
    val enabled: Boolean = true,
    val targetGroup: String = "",
    val createdAt: Long = 0L,
) : Parcelable {
    override fun writeToParcel(parcel: Parcel, flags: Int) {
        Parcelizer.encodeToParcel(serializer(), parcel, this)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ProxyChainEntry> {
        override fun createFromParcel(parcel: Parcel): ProxyChainEntry =
            Parcelizer.decodeFromParcel(serializer(), parcel)

        override fun newArray(size: Int): Array<ProxyChainEntry?> = arrayOfNulls(size)
    }
}

@Serializable
data class CustomTopology(
    val nodes: List<CustomNodeEntry> = emptyList(),
    val chains: List<ProxyChainEntry> = emptyList(),
) : Parcelable {
    override fun writeToParcel(parcel: Parcel, flags: Int) {
        Parcelizer.encodeToParcel(serializer(), parcel, this)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<CustomTopology> {
        override fun createFromParcel(parcel: Parcel): CustomTopology =
            Parcelizer.decodeFromParcel(serializer(), parcel)

        override fun newArray(size: Int): Array<CustomTopology?> = arrayOfNulls(size)
    }
}

@Serializable
data class ParseNodesResponse(
    val ok: Boolean = false,
    val nodes: List<CustomNodeEntry> = emptyList(),
    val error: String = "",
)

@Serializable
data class SelectableNodeItem(
    val name: String = "",
    val title: String = "",
    val type: String = "",
    val server: String = "",
    val delay: Int = 0,
    val udp: Boolean = true,
    val dialerProxy: String = "",
    val providerName: String = "",
    val isGroup: Boolean = false,
    val isCustom: Boolean = false,
    val isChain: Boolean = false,
)
