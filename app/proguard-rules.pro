# ChargeMeter R8 rules.

# Room generated implementations are referenced reflectively by the runtime.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-dontwarn androidx.room.paging.**

# Hilt/Dagger generated components.
-keep,allowobfuscation @interface dagger.hilt.android.AndroidEntryPoint

# We reach into the hidden PowerProfile class to read design capacity. R8 must not
# assume the reflective target is absent; the lookup is fully guarded at runtime.
-dontwarn com.android.internal.os.PowerProfile

# Glance/AppWidget receivers are instantiated by the framework from the manifest.
-keep class com.chargemeter.app.widget.** { *; }

# Kotlin coroutines internals.
-dontwarn kotlinx.coroutines.**
