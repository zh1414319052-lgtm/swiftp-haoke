# Compile-time only annotations that R8 cannot resolve.
-dontwarn javax.annotation.Nullable
-dontwarn javax.annotation.concurrent.GuardedBy

# Keep FTP command reflective constructors
-keepclassmembers,allowobfuscation class be.ppareit.swiftp.server.* {
  <init>(...);
}

# Keep Gson TypeToken and all persisted JSON model classes
-keep class com.google.gson.reflect.TypeToken
-keep class * extends com.google.gson.reflect.TypeToken
-keep public class * implements java.lang.reflect.Type
-keep class be.ppareit.swiftp.users.FtpUser { *; }
-keep class be.ppareit.swiftp.users.TempGuest { *; }
-keep class be.ppareit.swiftp.utils.TransferRecord { *; }
-keep class be.ppareit.swiftp.utils.TrashEntry { *; }
-keep class be.ppareit.swiftp.utils.ClipboardNote { *; }
-keep class be.ppareit.swiftp.utils.SceneProfile { *; }
-keep class be.ppareit.swiftp.utils.ConfigBackupManager$** { *; }
-keep class be.ppareit.swiftp.updates.** { *; }
