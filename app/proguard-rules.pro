# kotlinx.serialization models & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class io.github.zymb26.draftdeck.data.**$$serializer { *; }
-keepclassmembers class io.github.zymb26.draftdeck.data.** {
    *** Companion;
}
-keepclassmembers class io.github.zymb26.draftdeck.data.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class io.github.zymb26.draftdeck.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class io.github.zymb26.draftdeck.ai.**$$serializer { *; }
-keepclassmembers class io.github.zymb26.draftdeck.ai.** {
    *** Companion;
}
-keepclassmembers class io.github.zymb26.draftdeck.ai.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class io.github.zymb26.draftdeck.ai.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Google Tink & Keystore protobufs
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn java.lang.invoke.MethodHandle

# OkHttp / Okio optional non-Android runtimes
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn javax.annotation.**
