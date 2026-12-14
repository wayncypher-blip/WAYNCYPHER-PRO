-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class com.wayncypher.app.Song { *; }
-keep class com.wayncypher.app.Video { *; }
-keep class com.wayncypher.app.Playlist { *; }
-keep class com.wayncypher.app.Rec { *; }
-keep class com.wayncypher.app.EqPreset { *; }
-keep class com.wayncypher.app.MediaBookmark { *; }
-keep class com.wayncypher.app.LrcResult { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

-keep class ai.onnxruntime.** { *; }
-keepclassmembers class ai.onnxruntime.** {
    native <methods>;
    <fields>;
    <methods>;
}
-dontwarn ai.onnxruntime.**

-keep class com.wayncypher.app.FourStemSet { *; }
-keep class com.wayncypher.app.StemPair { *; }
-keep class com.wayncypher.app.TrackAnalysis { *; }
