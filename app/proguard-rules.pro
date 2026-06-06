-keep class org.tensorflow.lite.** { *; }
-keep class org.tensorflow.lite.support.** { *; }
-dontwarn org.tensorflow.lite.**
-dontwarn org.tensorflow.lite.support.**

-keepclassmembers class * {
    native <methods>;
}

-keepattributes *Annotation*
