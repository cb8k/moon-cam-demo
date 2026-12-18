# OkHttp ships consumer rules. Keep Kotlin metadata for readable crash traces.
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Existing background jobs resolve their persisted worker class by its previous name.
-keep class io.github.noisystyle.nxtcam.GenerationWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# MediaPipe Tasks 0.10.35 does not ship consumer keep rules; its native graph
# uses literal class/member names for Java callbacks as well as JNI entrypoints.
# Only isolated release builds ship this dependency.
# Retain exported JNI entrypoints, including descriptor types, without rooting
# unrelated Java wrappers. The .aar omits the protos used by Graph's optional
# template overload and GraphProfiler, neither used by Moon or TaskRunner.
-keepclasseswithmembers,includedescriptorclasses,allowshrinking class com.google.mediapipe.** {
    native <methods>;
}
-keep class com.google.mediapipe.framework.MediaPipeException {
    <init>(int, java.lang.String);
    <init>(int, byte[]);
}
-keep class com.google.mediapipe.framework.Packet {
    static com.google.mediapipe.framework.Packet create(long);
}
-keep class com.google.mediapipe.framework.ProtoUtil$SerializedMessage {
    <init>();
    java.lang.String typeName;
    byte[] value;
}
-keep interface com.google.mediapipe.framework.PacketListCallback {
    void process(java.util.List);
}
-keepclassmembers class * implements com.google.mediapipe.framework.PacketListCallback {
    void process(java.util.List);
}
-keep,includedescriptorclasses interface com.google.mediapipe.framework.TextureReleaseCallback {
    void release(com.google.mediapipe.framework.GlSyncToken);
}
-keepclassmembers class * implements com.google.mediapipe.framework.TextureReleaseCallback {
    void release(com.google.mediapipe.framework.GlSyncToken);
}

# --- Release (R8) keeps, each tied to a name that escapes the APK ---
# Crash traces stay readable via the archived mapping file.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Manifest components: AGP's aapt rules already keep these; spelled out because
# res/xml/moon_shortcuts.xml hardcodes LaunchActivity as targetClass and the
# notification-listener component name is persisted by the system in
# enabled_notification_listeners (MoonAutoConfirm) across upgrades.
# MoonPaymentListener exists only in the commercial tree; the rule is inert
# (warning only) in the open tree, keeping both files identical.
-keep class io.github.mooncam.app.LaunchActivity { public <init>(); }
-keep class io.github.mooncam.app.MainActivity { public <init>(); }
-keep class io.github.mooncam.app.OnboardingActivity { public <init>(); }
-keep class io.github.mooncam.app.AgentArchiveActivity { public <init>(); }
-keep class io.github.mooncam.app.MoonPaymentListener { public <init>(); }

# WorkManager persists the worker class name in its DB; pending jobs enqueued
# by the previous (debug-signed, unobfuscated) build must still resolve after
# upgrading to a release build. Work's consumer rules add -keepnames for
# ListenableWorker subclasses; this also roots the class.
-keep class io.github.mooncam.app.GenerationWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Enum constant names are persisted (GenerationStore look/quality/status/
# provider/pauseEvidence, film/body/settings prefs) and read back with
# valueOf()/entries name matching across upgrades; forbid R8 enum rewriting
# from changing the persisted vocabulary. Unused enums may still shrink away.
-keepclassmembers,allowshrinking enum io.github.mooncam.app.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Deliberately no keeps for: model/data classes (all JSON is hand-written
# org.json with literal keys; no Gson/Moshi/kotlinx-serialization, no
# Parcelable/Serializable models, no Class.forName/getIdentifier/JS bridges
# in app code), CameraX/OkHttp/AppCompat/WorkManager internals (each ships
# consumer rules), and layout custom views (AGP aapt rules keep them).
