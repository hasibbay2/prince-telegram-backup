# TDLib: native code accesses Java classes/fields by name — never obfuscate.
-keep class org.drinkless.tdlib.** { *; }
-keepclassmembers class org.drinkless.tdlib.** { *; }

# WorkManager instantiates workers by class name.
-keep class com.prince.tgbackup.BackupWorker { *; }
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }

# Room generated implementations are looked up reflectively.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class com.prince.tgbackup.**_Impl { *; }

-dontwarn org.drinkless.tdlib.**
