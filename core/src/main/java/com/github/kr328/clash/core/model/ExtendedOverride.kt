package com.github.kr328.clash.core.model

import android.os.Parcel
import android.os.Parcelable
import com.github.kr328.clash.core.util.Parcelizer
import kotlinx.serialization.Serializable

@Serializable
data class ExtendedOverride(
    var enabled: Boolean = false,
    var subscriptionUserAgent: String = "",
    var prependRules: List<String> = emptyList(),
    var appendRules: List<String> = emptyList(),
    var proxyIncludeRegex: String = "",
    var proxyExcludeRegex: String = "",
    var preferMrsBinary: Boolean = false,
    var dnsTemplate: String = "",
    var mergeYaml: String = "",
    var quickRules: List<String> = emptyList(),
) : Parcelable {
    override fun writeToParcel(parcel: Parcel, flags: Int) {
        Parcelizer.encodeToParcel(serializer(), parcel, this)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ExtendedOverride> {
        override fun createFromParcel(parcel: Parcel): ExtendedOverride =
            Parcelizer.decodeFromParcel(serializer(), parcel)

        override fun newArray(size: Int): Array<ExtendedOverride?> = arrayOfNulls(size)
    }
}
