# Add project specific ProGuard rules here.

# ─── Our NativeProxy JNI object ───
-keep class com.podlets.tgproxy.NativeProxy { *; }

# ─── ProxyService (foreground service, must not be obfuscated) ───
-keep class com.podlets.tgproxy.ProxyService { *; }

# ─── DataStore ───
-keep class androidx.datastore.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}

# ─── Coroutines ───
-dontwarn kotlinx.coroutines.**
-keep class kotlinx.coroutines.** { *; }
-keepclassmembers class kotlinx.coroutines.** { *; }

# ─── Compose ───
-dontwarn androidx.compose.**
-keep class androidx.compose.runtime.** { *; }
-keep class androidx.compose.ui.** { *; }
-keep @androidx.compose.runtime.Composable class * { *; }

# ─── Keep native .so loaders ───
-keepclasseswithmembernames class * {
    native <methods>;
}
