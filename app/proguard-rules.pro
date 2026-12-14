# PH Studio 1.7 — Verified R8 / ProGuard Configuration
# Preserves Moshi generated adapters, Room entities/DAOs, Kotlin reflection metadata
# needed by serialization, ML Kit offline segmentation models, and stack trace line numbers.

-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# --- Moshi Codegen & Kotlin Adapters ---
-keep class com.squareup.moshi.** { *; }
-keepclasseswithmembers class * {
    @com.squareup.moshi.FromJson <methods>;
    @com.squareup.moshi.ToJson <methods>;
}
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class **JsonAdapter {
    public <init>(com.squareup.moshi.Moshi);
    public <init>(com.squareup.moshi.Moshi, java.lang.reflect.Type[]);
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# --- PH Studio Persisted Domain, HDR, Optics, Restoration, AI Mask, RAW & LUT Models ---
-keep class com.example.domain.model.** { *; }
-keep class com.example.hdr.** { *; }
-keep class com.example.optics.** { *; }
-keep class com.example.restoration.** { *; }
-keep class com.example.aimask.** { *; }
-keep class com.example.raw.** { *; }
-keep class com.example.lut.** { *; }
-keep class com.example.data.local.** { *; }

# --- Room Database ---
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# --- ML Kit On-Device Segmentation (Selfie & Subject) ---
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.android.libraries.vision.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
