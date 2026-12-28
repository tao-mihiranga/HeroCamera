# ML Kit / CameraX model & reflection entry points
-keep class com.google.mlkit.** { *; }
-keep class androidx.camera.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn androidx.camera.**
-keepattributes Signature
-keepattributes *Annotation*
