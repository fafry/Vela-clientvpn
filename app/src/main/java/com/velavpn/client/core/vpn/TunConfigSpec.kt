package com.velavpn.client.core.vpn

import android.os.Parcel
import android.os.Parcelable

/**
 * Serializable specification sent from isolated engine worker processes (:singbox)
 * to VelaVpnService (:vpn) so only the single VpnService process builds & establishes TUN.
 */
data class TunConfigSpec(
    val sessionName: String = "Vela",
    val mtu: Int = 1400,
    val autoRoute: Boolean = true,
    val inet4Addresses: List<String> = emptyList(),
    val inet6Addresses: List<String> = emptyList(),
    val inet4Routes: List<String> = emptyList(),
    val inet6Routes: List<String> = emptyList(),
    val dnsServers: List<String> = emptyList(),
    val splitMode: String = "EXCLUDE_SELECTED",
    val splitPackages: List<String> = emptyList(),
    val extraExcludePackages: List<String> = emptyList(),
    val blockIpv6InIpv4Mode: Boolean = true,
) : Parcelable {

    override fun describeContents(): Int = 0

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(sessionName)
        parcel.writeInt(mtu)
        parcel.writeInt(if (autoRoute) 1 else 0)
        parcel.writeStringList(inet4Addresses)
        parcel.writeStringList(inet6Addresses)
        parcel.writeStringList(inet4Routes)
        parcel.writeStringList(inet6Routes)
        parcel.writeStringList(dnsServers)
        parcel.writeString(splitMode)
        parcel.writeStringList(splitPackages)
        parcel.writeStringList(extraExcludePackages)
        parcel.writeInt(if (blockIpv6InIpv4Mode) 1 else 0)
    }

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<TunConfigSpec> = object : Parcelable.Creator<TunConfigSpec> {
            override fun createFromParcel(parcel: Parcel): TunConfigSpec {
                val sessionName = parcel.readString() ?: "Vela"
                val mtu = parcel.readInt()
                val autoRoute = parcel.readInt() != 0
                val inet4Addresses = parcel.createStringArrayList().orEmpty()
                val inet6Addresses = parcel.createStringArrayList().orEmpty()
                val inet4Routes = parcel.createStringArrayList().orEmpty()
                val inet6Routes = parcel.createStringArrayList().orEmpty()
                val dnsServers = parcel.createStringArrayList().orEmpty()
                val splitMode = parcel.readString() ?: "EXCLUDE_SELECTED"
                val splitPackages = parcel.createStringArrayList().orEmpty()
                val extraExcludePackages = parcel.createStringArrayList().orEmpty()
                val blockIpv6InIpv4Mode = parcel.readInt() != 0
                return TunConfigSpec(
                    sessionName = sessionName,
                    mtu = mtu,
                    autoRoute = autoRoute,
                    inet4Addresses = inet4Addresses,
                    inet6Addresses = inet6Addresses,
                    inet4Routes = inet4Routes,
                    inet6Routes = inet6Routes,
                    dnsServers = dnsServers,
                    splitMode = splitMode,
                    splitPackages = splitPackages,
                    extraExcludePackages = extraExcludePackages,
                    blockIpv6InIpv4Mode = blockIpv6InIpv4Mode,
                )
            }

            override fun newArray(size: Int): Array<TunConfigSpec?> = arrayOfNulls(size)
        }

        fun parseCidr(raw: String): Pair<String, Int>? {
            val trimmed = raw.trim()
            val slash = trimmed.lastIndexOf('/')
            if (slash <= 0 || slash >= trimmed.length - 1) return null
            val addr = trimmed.substring(0, slash).trim()
            val prefix = trimmed.substring(slash + 1).trim().toIntOrNull() ?: return null
            if (addr.isEmpty() || prefix < 0) return null
            val maxPrefix = if (addr.contains(':')) 128 else 32
            if (prefix > maxPrefix) return null
            return addr to prefix
        }
    }
}
