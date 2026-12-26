# XDrop release proguard rules
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.xdrop.app.**$$serializer { *; }
-keepclassmembers class com.xdrop.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.xdrop.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# AGP 9.0 R8 Full Mode 反射构造函数保留规则（WorkManager / Room / AppStartup）
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
    <init>();
}
-keep class * implements androidx.startup.Initializer {
    public <init>();
    <init>();
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
