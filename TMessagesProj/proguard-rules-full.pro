# Plugins
-keep class com.vibegram.messenger.api.** { *; }
-keep class com.vibegram.messenger.plugins.** { *; }
# Plugins hook and call the app's own methods by name. Members the app uses are kept as they are (not inlined, merged or
# renamed) so a hook finds them; members nothing uses may still be removed, so the APK does not grow much.
-keep,allowshrinking class com.vibegram.messenger.** { *; }
-keep,allowshrinking class org.telegram.ui.** { *; }
-keep,allowshrinking class org.telegram.tgnet.** { *; }
-keep class com.exteragram.hook.** { *; }
-keep class !org.telegram.messenger.R,!org.telegram.messenger.R$*,org.telegram.messenger.* { *; }
-keep class org.telegram.messenger.R
-keep class org.telegram.messenger.R$* { public static <fields>; }
-keep class de.robv.android.xposed.** { *; }
-keep class com.exteragram.hook.ExteraHook { *; }
-keep class android_utils.** { *; }
-keep class client_utils.** { *; }
-keep class org.mvel2.** { *; }
-dontwarn org.mvel2.**
-keep class okhttp3.** { *; }
-keep class com.google.android.material.** { *; }
-keep class com.android.dx.** { *; }
-keep class kotlin.** { *; }
-dontwarn androidx.car.app.SurfaceCallback
-dontwarn androidx.car.app.SurfaceContainer
-dontwarn java.awt.Component
-dontwarn javax.script.**