# Keep kotlinx.serialization serializers for .mtr lab persistence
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
