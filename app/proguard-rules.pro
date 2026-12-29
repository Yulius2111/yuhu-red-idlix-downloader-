# Nama kelas tidak diacak supaya log crash tetap terbaca
-dontobfuscate
# Kode aplikasi dipertahankan utuh (JNI Rust dan jembatan JavaScript); R8 memangkas library
-keep class com.maglev.** { *; }
-keep class expo.** { *; }
# Decoder FFmpeg dimuat ExoPlayer lewat refleksi
-keep class androidx.media3.decoder.** { *; }
-keep class io.github.anilbeesetti.nextlib.** { *; }
-keepattributes SourceFile,LineNumberTable,*Annotation*
