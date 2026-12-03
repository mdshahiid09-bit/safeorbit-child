-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class com.safeorbit.android.viewmodel.** { *; }
-keep class com.safeorbit.android.util.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepclassmembers class * {
    @com.google.firebase.database.PropertyName <fields>;
    @com.google.firebase.database.PropertyName <methods>;
}
