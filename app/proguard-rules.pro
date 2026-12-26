# Mobile Tracer ProGuard / R8 Rules

# Keep kotlinx.serialization generated serializers and serializable models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.mobiletracer.engine.**$$serializer { *; }
-keepclassmembers class com.mobiletracer.engine.** {
    *** Companion;
}
-keepclasseswithmembers class com.mobiletracer.engine.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Room Database entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# Keep Kotlin coroutines metadata
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
