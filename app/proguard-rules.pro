# Keep kotlinx.serialization models, enums, and generated serializers
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.separ.mhyscanner.model.**$$serializer { *; }
-keepclassmembers class com.separ.mhyscanner.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.separ.mhyscanner.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep enum com.separ.mhyscanner.model.** { *; }
-keep class com.separ.mhyscanner.model.Account { *; }
-keep class com.separ.mhyscanner.model.AppSettings { *; }
-keep class com.separ.mhyscanner.model.FavoriteRoom { *; }
-keep class com.separ.mhyscanner.model.PersistedConfig { *; }

# Suppress harmless optional platform warnings from OkHttp / Okio
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn java.nio.file.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
