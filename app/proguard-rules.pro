# ReShift ProGuard & R8 Optimization Rules

# Koin Dependency Injection
-keep class org.koin.** { *; }

# Gson Serialization & Annotations
-keep class com.google.gson.** { *; }
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod,InnerClasses

# Keep Data Models for JSON Serialization/Deserialization
-keep class ox.fzer0x.snakeloader.data.** { *; }
-keep class ox.fzer0x.snakeloader.network.** { *; }
-keep class ox.fzer0x.snakeloader.spoofer.** { *; }
-keep class ox.fzer0x.snakeloader.CodeShareProject { *; }
-keep class ox.fzer0x.snakeloader.DownloadedScript { *; }
-keep class ox.fzer0x.snakeloader.ModuleMetadata { *; }
-keep class ox.fzer0x.snakeloader.ZygiskConfig { *; }
-keep class ox.fzer0x.snakeloader.ZygiskAppEntry { *; }

# Keep IL2CPP Data Models (declared in ui.viewmodels) for Gson
-keep class ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData { *; }
-keep class ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData { *; }
-keep class ox.fzer0x.snakeloader.ui.viewmodels.Il2CppFieldData { *; }
-keep class ox.fzer0x.snakeloader.ui.viewmodels.Il2CppPropertyData { *; }
-keep class ox.fzer0x.snakeloader.ui.viewmodels.Il2CppFilter { *; }
-keep class ox.fzer0x.snakeloader.ui.viewmodels.AgentLogStep { *; }
-keep class ox.fzer0x.snakeloader.ui.viewmodels.AiTelemetryInfo { *; }

# Keep AI Power Management Config models for Gson
-keep class ox.fzer0x.snakeloader.ai.LlmPowerConfig { *; }
-keep class ox.fzer0x.snakeloader.ai.LlmPowerProfile { *; }
-keep class ox.fzer0x.snakeloader.ai.KvCacheQuantType { *; }
-keep class ox.fzer0x.snakeloader.ai.CpuAffinityMode { *; }
-keep class ox.fzer0x.snakeloader.ai.ThermalGuardPolicy { *; }
-keep class ox.fzer0x.snakeloader.ai.DeviceRamTier { *; }

# Native JNI Methods & Engine
-keep class ox.fzer0x.snakeloader.decompiler.NativeAsmEngine {
    native <methods>;
}
-keepclassmembers class ox.fzer0x.snakeloader.ai.OnDeviceLlmEngine {
    native <methods>;
}
-keep interface ox.fzer0x.snakeloader.ai.OnDeviceLlmEngine$NativeProgressCallback {
    *;
}
-keep class * implements ox.fzer0x.snakeloader.ai.OnDeviceLlmEngine$NativeProgressCallback {
    public void onProgress(int, java.lang.String);
}

# Xposed and LibXposed Entry Points
-keep class ox.fzer0x.snakeloader.xposed.** { *; }
-keepclassmembers class ox.fzer0x.snakeloader.xposed.** { *; }
-keep class io.github.libxposed.service.** { *; }

# Keep App Class and Manifest Components
-keep class ox.fzer0x.snakeloader.ReShiftApp { *; }
-keep class ox.fzer0x.snakeloader.MainActivity { *; }
-keep class ox.fzer0x.snakeloader.FridaService { *; }
