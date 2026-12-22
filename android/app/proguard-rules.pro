# Riduzione dell'app (R8): si toglie il codice delle librerie che non usiamo, ma i nomi restano quelli veri.
# Così le segnalazioni di errore si leggono ancora e niente che cerca una classe per nome si rompe.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Il nostro codice resta tutto: pesa poco e in parte è chiamato dalle pagine web (JavascriptInterface)
-keep class com.kappagprime.primebroadcaster.** { *; }

# SRT: la parte nativa (libsrtdroid.so) crea e legge queste classi per nome, R8 non può accorgersene
-keep class io.github.thibaultbee.srtdroid.** { *; }

# RTMP: Live.dropLive() cerca getJavaSocket per nome
-keep class com.pedro.** { *; }

# Metodi nativi in generale
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# Dipendenze facoltative di OkHttp e Ktor che su Android non ci sono
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
