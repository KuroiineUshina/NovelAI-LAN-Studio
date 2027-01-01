# Retain every entry point, field, coroutine and worker in the native app.
-keep class studio.nativeapp.** { *; }
-keep class androidx.work.** { *; }
