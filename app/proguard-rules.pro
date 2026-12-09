# R8 optimizes the libraries (Compose, media3, OkHttp); Movio's own code is kept as written,
# since parts of it are reached by name (the web player's JavaScript bridge, workers, services).
-keep class com.g41us.movio.** { *; }
-keepattributes SourceFile,LineNumberTable
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
