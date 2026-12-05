-keep class android.car.** {*;}
-keep class android.app.** {*;}

-dontwarn android.**
-dontwarn com.platform.bdstar.drive.*
-dontwarn com.yuante.api.YuanTeManager

-keep @dagger.hilt.android.lifecycle.HiltViewModel class * { *; }

-keep class com.umeng.** { *; }
-keep class com.uc.** { *; }
-keep class com.efs.** { *; }

# 华为分享协议层：JNI 靠类名+方法名找符号，混淆后 System.loadLibrary 找不到入口。
-keep class com.bandwa.openadb.hishare.HiShareNative { *; }
-keepclasseswithmembernames class com.bandwa.openadb.hishare.HiShareNative { native <methods>; }
