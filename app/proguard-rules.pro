# General Android & Kotlin attributes
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-keepclassmembers class * {
    native <methods>;
}

# VibeBrowser / App classes
-keep class com.vibe.browser.** { *; }

# llama.cpp Kotlin JNI bridge
-keep class org.nehuatl.llamacpp.** { *; }
-dontwarn org.nehuatl.llamacpp.**

# Mozilla GeckoView
-keep class org.mozilla.** { *; }
-dontwarn org.mozilla.**

# AndroidX Security Crypto / Tink
-keep class com.google.crypto.tink.** { *; }
-keep class androidx.security.crypto.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn androidx.security.crypto.**

# Common harmless annotation/crypto warnings in R8
-dontwarn java.beans.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.**
-dontwarn com.google.j2objc.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
