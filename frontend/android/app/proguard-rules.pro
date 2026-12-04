# MNC (Mission No Caste) — R8 / ProGuard Optimization & Obfuscation Rules

# Preserve source file and line numbers for mapping.txt crash analysis
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# --- KOTLIN & COROUTINES ---
-keepclassmembers class * extends kotlinx.coroutines.internal.MainDispatcherFactory {
    <init>(...);
}
-keepclassmembers class kotlinx.coroutines.android.AndroidDispatcherFactory {
    <init>(...);
}

# --- ROOM DATABASE ---
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
-keepclassmembers class * {
    @androidx.room.* <fields>;
    @androidx.room.* <methods>;
}
-keep class com.example.data.** { *; }

# --- OKHTTP & NETWORKING ---
-keepclassmembers class okhttp3.internal.publicsuffix.PublicSuffixDatabase {
    private byte[] publicSuffixListBytes;
    private byte[] publicSuffixExceptionListBytes;
}
-dontwarn okhttp3.internal.platform.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement

# --- MEDIA3 EXOPLAYER ---
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# --- COIL IMAGE LOADING ---
-keep class coil.** { *; }
-dontwarn coil.**

# --- JETPACK COMPOSE ---
-keep class androidx.compose.** { *; }
-dontwarn androidx.compose.**

# --- BUILD CONFIG ---
-keep class com.example.BuildConfig { *; }
