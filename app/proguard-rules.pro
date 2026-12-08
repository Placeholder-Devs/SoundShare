# R8 rules for SoundShare release builds.

# libsoundshare_jni.so (rust/soundshare-jni) binds its entry points by JNI name, e.g.
#   Java_com_example_soundshare_surround_NativeSurroundEngine_nativeCreateHost
#   Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsCreate
# so the two facade classes and their native methods must keep their exact names and descriptors.
-keep class com.example.soundshare.surround.NativeSurroundEngine {
    native <methods>;
    static boolean isAvailable();
}
-keep class com.example.soundshare.fileshare.NativeFileShareEngine {
    native <methods>;
    static boolean isAvailable();
}
-keep class com.example.soundshare.binaural.NativeBinauralEngine {
    native <methods>;
    static boolean isAvailable();
}

# Native code calls back into Java with GetMethodID(<runtime class of the callback object>, name, descriptor):
#   surround: onStateChanged, onDiscovered, onRoleChanged, onRoster, onPairingCode, onPeerEvent,
#             onCalibrationArm, onCalibrationResult   (rust/soundshare-jni/src/jni_api.rs CB_DESCRIPTORS)
#   party:    onFsEvent(IIJLjava/lang/String;[B)V     (rust/soundshare-jni/src/fileshare/jni_fs.rs)
#   binaural: onBinauralEvent(IJJLjava/lang/String;[B)V, onTelemetry([F[B)V
# Keep the interfaces (no merging into their single implementation) and the implementing methods' names.
-keep interface com.example.soundshare.surround.NativeSurroundEngine$Callback { *; }
-keepclassmembers class * implements com.example.soundshare.surround.NativeSurroundEngine$Callback {
    public void on*(...);
}
-keep interface com.example.soundshare.fileshare.NativeFileShareEngine$Callback { *; }
-keepclassmembers class * implements com.example.soundshare.fileshare.NativeFileShareEngine$Callback {
    public void onFsEvent(int, int, long, java.lang.String, byte[]);
}
-keep interface com.example.soundshare.binaural.NativeBinauralEngine$Callback { *; }
-keepclassmembers class * implements com.example.soundshare.binaural.NativeBinauralEngine$Callback {
    public void onBinauralEvent(int, long, long, java.lang.String, byte[]);
    public void onTelemetry(float[], byte[]);
}

# Descriptor types used by the native methods above (String, ByteBuffer, arrays) are platform classes; the
# Callback parameter types are kept by the rules above. The Rust side looks up no other app classes
# (no FindClass).

# Reflection: SettingsRepository.notifySettingChanged calls the private static
# SettingsFragment.notifyChange(String) by name, so it must keep that name.
-keepclassmembers class com.example.soundshare.SettingsFragment {
    private static void notifyChange(java.lang.String);
}

# Keep line numbers in crash traces; the mapping file (build/outputs/mapping/release/mapping.txt) restores names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
