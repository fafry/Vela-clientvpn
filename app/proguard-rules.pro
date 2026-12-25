# Core native engines
-keep class io.nekohasekai.libbox.** { *; }
-dontwarn io.nekohasekai.libbox.**

-keep class velatun.** { *; }
-dontwarn velatun.**

-keep class go.** { *; }
-dontwarn go.**

# Rust JNI bridge (libvela_core.so)
-keep class com.velavpn.client.core.nativebridge.RustCoreBridge { *; }
-keep class com.velavpn.client.core.nativebridge.RustCoreBridge$** { *; }
-keepclassmembers,includedescriptorclasses class com.velavpn.client.core.nativebridge.RustCoreBridge {
    native <methods>;
}

# Core VPN, Subscription, Backup, Routing Profiles, Diagnostics & Native Bridge packages
-keep class com.velavpn.client.core.** { *; }
-keep class com.velavpn.client.core.routing.** { *; }
-keep class com.velavpn.client.core.diagnostics.** { *; }
-keep class com.velavpn.client.core.vpn.IVpnHostBridge { *; }
-keep class com.velavpn.client.core.vpn.IVpnHostBridge$** { *; }
-keep class com.velavpn.client.core.vpn.IVpnEngineWorker { *; }
-keep class com.velavpn.client.core.vpn.IVpnEngineWorker$** { *; }
-keep class com.velavpn.client.core.vpn.TunConfigSpec { *; }
-keep class com.velavpn.client.core.vpn.TunConfigSpec$** { *; }
-keep class com.velavpn.client.core.vpn.VelaVpnService { *; }
-keep class com.velavpn.client.core.vpn.XrayWorkerService { *; }
-keep class com.velavpn.client.core.vpn.SingBoxWorkerService { *; }
-keep class com.velavpn.client.core.vpn.BootCompletedReceiver { *; }
# PersistedRuntimeState includes v1.2.1 fields: sessionGeneration, lastHeartbeatAtMs
-keep class com.velavpn.client.core.vpn.VpnIpcBridge$PersistedRuntimeState { *; }
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}
-keep class com.velavpn.client.core.subscription.ProxyProtocol { *; }
-keep class com.velavpn.client.core.subscription.ProxyOutboundSpec { *; }
-keep class com.velavpn.client.core.subscription.WireGuardConfCodec { *; }
-keep class com.velavpn.client.core.vpn.AmneziaWgNativeConfigDto { *; }
-keep class com.velavpn.client.core.vpn.AmneziaWgConfigBuilder { *; }
-keep class com.velavpn.client.core.vpn.AmneziaWgTunParams { *; }
-keep class com.velavpn.client.core.backup.BackupManualNodeDto { *; }
-keep class com.velavpn.client.core.backup.BackupTunnelSettingsDto { *; }
-keep class com.velavpn.client.core.backup.VelaBackupDto { *; }
-keep class com.velavpn.client.core.backup.VelaEncryptedBackupDto { *; }
-keep class com.velavpn.client.core.backup.BackupRestoreMode { *; }
-keep class com.velavpn.client.core.backup.BackupRestoreSummary { *; }
-keep class com.velavpn.client.core.vpn.LocalProxyConfig { *; }
-keep class com.velavpn.client.core.vpn.RuleSetMetadata { *; }
-keep class com.velavpn.client.core.update.GitHubReleaseDto { *; }
-keep class com.velavpn.client.core.update.GitHubAssetDto { *; }
-keep class com.velavpn.client.core.connections.ConnectionEvent { *; }
-keepclassmembers enum com.velavpn.client.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Room entities, DAOs, database & encrypted prefs
-keep class com.velavpn.client.data.db.** { *; }
-keep class com.velavpn.client.data.prefs.** { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Keep attributes required by Kotlinx Serialization, Room & Reflection
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations

# Strictly preserve Kotlinx Serialization models, Companions and $$serializer under R8 fullMode
-keep,includedescriptorclasses class com.velavpn.client.**$$serializer { *; }
-keep,includedescriptorclasses class com.velavpn.client.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
    *;
}
-keep @kotlinx.serialization.Serializable class com.velavpn.client.** { *; }
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
    @kotlinx.serialization.SerialName <fields>;
}

# OkHttp / Okio / optional Gson compatibility
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
-dontwarn com.google.gson.**
-keepclassmembers class okhttp3.** { *; }
-keepattributes Signature

# ErrorProne annotations referenced transitively by Tink / AndroidX Security
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.CheckReturnValue
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn com.google.errorprone.annotations.RestrictedApi
