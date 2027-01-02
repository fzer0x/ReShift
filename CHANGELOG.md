# ReShift Changelog

All notable changes, design system unification, IL2CPP Inspector features, Frida binary upgrades, launcher fixes, and Autonomous AI Agent capabilities are documented in this file.

---

## [1.3.1] - 2026-03-01 - Native Dobby Inline Hook & Patch Generator, Undetected Frida Gadget Preset, Built-in Script Repo, Per-Module Runtime Config & Overlay Control

### Hardware Spoofer API 102 Overhaul, Widevine ID, Java-Only Mode & 16 KB Page Size Support (`LibXposedInit.kt`, `XposedInit.kt`, `FingerprintSpooferHook.kt`, `XposedServiceManager.kt`, `DeviceSpooferManager.kt`, `DeviceProfile.kt`, `DeviceSpooferPresets.kt`, `DeviceSpooferViewModel.kt`, `DeviceSpooferScreen.kt`, `AppsScreen.kt`, `spoofer-native.cpp`, `libs.versions.toml`, `app/build.gradle.kts`, `HardwareSpooferUnitTest.kt`)
- **Pure libxposed API 102 Backend & Live Hot-Reload**: Replaced legacy `XposedHelpers` calls in `LibXposedInit` with a framework-agnostic `SpoofHookBackend` using `XposedModule.hook(method).setId(id).setExceptionMode(PROTECTIVE)`, plus full `onModuleLoaded` / `onHotReloading` / `onHotReloaded` lifecycle handling that passes fresh `config_json` in `extras` and updates or deactivates native `g_config` (`disableNativeSpoofer()`) before ClassLoader handoff.
- **Synchronous Config IPC & Instant Profile Switching**: Wired synchronous `.commit()` `XposedServiceManager.syncRemotePreferences()` (with bind-flush queue) and `MODE_WORLD_READABLE` legacy `SharedPreferences` fallback in `DeviceSpooferManager`. Fixed `setGlobalProfile()` and `addOrUpdateProfile()` to keep active `packageMappings` synchronized and force-stop all scoped packages (`scopePackages`) so device changes apply immediately without a reboot.
- **Widevine DRM ID & Security Level Controls**: Added `spoofWidevineId`, `widevineSecurityLevel` (`L1`/`L3`), `widevineSystemId`, and 32-byte (64-hex) `generateRandomWidevineId()`. Expanded `MediaDrm` hooks to cover `deviceUniqueId`, `provisioningUniqueId`, `securityLevel`, and `systemId`, with dedicated UI controls (master toggle, `L1`/`L3` chips, 1-tap randomizer, copy, and custom hex/seed edit dialog).
- **Java-Only Mode (`enableNativeHooks`)**: Added a master **"Enable Native C/C++ Hooks"** switch (`DeviceProfile.isNativeHooksEnabled`) so `libreshift_spoofer_native.so` is skipped when native hooking is disabled.
- **Native FD-Reuse Hardening & Stealth Parity (`spoofer-native.cpp`)**: Added a Dobby inline hook for `close`, `(st_dev, st_ino)` identity validation on virtual `/proc` FDs to eliminate FD-reuse corruption, lock-free 4-slot ring-buffered GPU strings (`g_gl_vendor_ptr`, `g_gl_renderer_ptr`, atomic `g_vk_vendor_id`), PLT/GOT `dl_iterate_phdr` filtering, and 32-bit `open64`/`fopen64` parity.
- **Android 15+ 16 KB Page Size Compatibility**: Upgraded `com.bytedance:bytehook` from `1.0.10` to `1.1.2` and scoped `abiFilters` to `arm64-v8a` / `armeabi-v7a` (with `pickFirsts += "**/libshadowhook.so"`), achieving `0x4000` (16 KB) ELF `LOAD` alignment across all 64-bit native libraries.
- **Build, SysProp, Telephony, Scope & UI Fixes**:
  - Fixed `Build.ID`, `Build.DISPLAY`, and `Build.VERSION.INCREMENTAL` parsing and aligned `ro.product.*`, `ro.build.*`, and Verified Boot property matching 1:1 between Java and C++ (including `SystemProperties.getInt`, `getLong`, and `getBoolean`).
  - Added per-profile carrier/SIM/ICCID/phone randomization, valid 15-digit IMSIs, unicast locally-administered MAC generation, `GLImpl` OpenGL hooking, `wlan`/`eth`/`p2p`-scoped `NetworkInterface.getHardwareAddress()`, and multi-core `/proc/cpuinfo` output.
  - Cleared `android` from `META-INF/xposed/scope.list` and `xposed_scope`, set legacy `xposedminversion=82`, and set unused `DeviceSpooferProvider` to `android:exported="false"`.
  - Fixed App Picker search trimming/space-normalization, IME `LazyColumn` height, root `pm list packages -3` fallback in `loadInstalledApps()`, and Widevine / Target Apps header layouts in `DeviceSpooferScreen.kt`.
- **Unit Tests**: Added `HardwareSpooferUnitTest.kt` (7 test suites covering fingerprint parsing, SysProp parity & non-overmatching, scope exclusion, Luhn-valid IMEI/ICCID, unicast MACs, Widevine 32-byte derivation, and Java-Only Mode).

### Zero-Frida Native Dobby Inline Hook & Patch Generator (`DobbyHookGenerator.kt`, `dobby-hook-runtime.cpp`, `spoofer-native.cpp`, `Il2CppScreen.kt`, `Il2CppViewModel.kt`)
- **Embedded Dobby Static Engine (`libreshift_spoofer_native.so` & `dobby_static`)**: Statically linked Dobby inline hook engine (`dobby_static`) with NearBranch Trampoline support (`dobby_enable_near_branch_trampoline()`), `DobbyHook`, `DobbyCodePatch`, `DobbyInstrument`, and `DobbySymbolResolver` C++ JNI bindings.
- **Declarative Dobby Hook Generator (`DobbyHookGenerator.kt`)**: Automatically generates standalone C++ inline hook source code (`DOBBY_CPP`) and declarative RVA patch JSON specs (`DOBBY_JSON`) for dumped IL2CPP & UE4 functions.
- **ARM64 Bytecode Presets & Zygisk Deployment**: Supports interactive patch presets (`RET_TRUE` `010080D2C0035FD6`, `RET_FALSE`, `RET_ZERO`, `NOP_FUNCTION`) with one-tap *"Deploy to Zygisk"* staging (`/data/adb/reshift/hooks/<pkg>.json`). On target app launch, Zygisk applies high-performance Dobby inline hooks or ARM64 bytecode patches at native load time with zero Frida runtime overhead and zero detectable `/proc/self/maps` Frida strings.
- **IL2CPP Export Switcher (`Il2CppScreen.kt`)**: Integrated a 3-way format switcher (`Frida JS`, `Dobby C++`, `Dobby JSON`) into the IL2CPP reverse engineering workflow.

### Undetected Frida Gadget Preset & Enhanced Release Fetching (`FridaApkPatcherEngine.kt`, `FridaPatcherScreen.kt`, `FridaApkPatcherTest.kt`)
- **Undetected Frida Gadget Preset**: Added `UNDETECTED` gadget source preset targeting `zer0def/undetected-frida` releases (fallback tag `17.32.3`, `undetected-frida-gadget-*.so.xz`) alongside Official, Florida, and StrongR presets.
- **Direct Fallback Release Assets**: Implemented `buildDirectFallbackAsset()` for direct gadget download URL resolution during API rate-limiting or offline scenarios.
- **Release API Optimization & Skipping**: Added multi-page release scanning (up to `MAX_RELEASE_SCAN_PAGES = 3`), release cache TTL (`RELEASE_CACHE_TTL_MS = 10 min`), repository URL cleaning (`cleanGitHubRepo`), tag normalization, and automatic empty release skipping (Florida, StrongR).
- **Patcher UI Step Redesign**: Streamlined `FridaPatcherScreen` into 5 clear step cards (Target Selection, Injection Method & Library, Frida Gadget Source, Custom Key, Patch Execution & Output) with `ReShiftCard`, `ReShiftButtonShape`, `SectionHeader`, and typography consistency.
- **Unit Tests**: Added test cases in `FridaApkPatcherTest.kt` for repository URL cleaning and release tag parsing.

### Dobby Hybrid Inline Hooking & Virtual ProcFS Stealth (`spoofer-native.cpp`, `dobby-hook-runtime.cpp`, `FingerprintSpooferHook.kt`)
- **Dobby & ByteHook Hybrid Architecture**: Integrated static Dobby inline hooks for critical libc functions (`__system_property_read_callback`, `openat`, `readlinkat`, `fstat`, `fstatfs`) alongside ByteHook PLT/GOT hooks in `libreshift_spoofer_native.so` to prevent `dlsym` and internal libc bypasses.
- **Virtual ProcFS File Descriptor Tracking**: Implemented `dup`, `dup2`, `dup3`, and `fcntl` fd cloning for virtual `/proc` fds with `PROC_SUPER_MAGIC` statfs type masking and zero `st_size` reporting.
- **Native Dobby JNI API**: Exposed `nativeDobbyGetVersion()` and `nativeDobbyPatchCode()` in `FingerprintSpooferHook.kt` for native code patching.

### Built-in Frida Script Repository & Module Library (`ReShiftModules/Repo/`, `README.md`)
- **Categorized Script Module Library**: Added a comprehensive repository of over 30 categorized Frida script modules under `assets/ReShiftModules/Repo/` covering Root/Jailbreak bypass, SSL Pinning, Biometrics, Anti-Debug, RASP, Play Integrity, System Services, Cross-Platform Runtimes, Crypto Interception, Network Traffic, Native Hooks, and OS-specific scripts.
- **Module Repository Documentation**: Created repository guide in `ReShiftModules/Repo/README.md` detailing metadata conventions, parameters, and execution rules.

### Per-Module Runtime & Parameter Management in Modules Tab (`ScriptRepository.kt`, `ScriptManager.kt`, `FridaManager.kt`, `MultiScriptLoader.kt`, `ModulesScreen.kt`, `ModuleDetailsScreen.kt`)
- **Module-Specific Runtime & Flag Config**: Expanded `ModuleMetadata` with `runtime` ("v8", "qjs", "default"), `useNoPause` (`--no-pause`), `useExceptorOff` (`--exceptor off`), and `scriptParams` (`Map<String, String>`).
- **Header Metadata Parser**: Automatically extracts `@runtime v8`, `@nopause`, `@exceptor off`, and `@param key=value` header comments from Frida scripts.
- **Dynamic Frida Launch Flags**: `FridaManager` checks assigned module parameters on launch or attach and dynamically passes `--runtime=v8`, `--no-pause`, and `--exceptor off` flags as required.
- **JS Parameter Ingestion**: `MultiScriptLoader` injects per-module `SCRIPT_PARAMS` and `SCRIPT_CONFIG` JS objects directly into each script closure at runtime.
- **Module Badges & Editor UI**: Added `V8 ENGINE` and `N PARAMS` badges to `ModuleListItem` cards in `ModulesScreen.kt`, alongside a dedicated *"MODULE LAUNCH PARAMETERS & RUNTIME"* editor section in `ModuleDetailsScreen.kt` and a quick-access `ModuleParametersDialog`.

### One-Tap Frida Script Injection & Target Selection (`ModulesScreen.kt`, `ModuleListItem`)
- **Direct Script Injection Action**: Added `PlayArrow` *"Start Frida Inject"* button directly to `ModuleListItem` cards and action menus.
- **Interactive App Picker**: Integrated target app selector dialog (`showInjectAppPicker`) for immediate target app selection, binding, and Frida injection.

### Soft Keyboard (IME) Insets & Dialog Focus Fixes (`ModuleDetailsScreen.kt`, `ScriptEditorScreen.kt`)
- **Dialog Window Properties**: Added `DialogProperties(usePlatformDefaultWidth = false)` and `.imePadding()` to `ModuleParametersDialog`, resolving soft keyboard IME focus bugs in Compose dialogs.
- **Keyboard Actions**: Added `KeyboardOptions` (`imeAction = ImeAction.Next / ImeAction.Done`) and `LocalFocusManager` for parameter key-value text fields.
- **Screen IME Padding**: Added `.imePadding()` to `ScriptEditorScreen` and `ModuleDetailsScreen` to automatically lift layouts when the soft keyboard appears.

### Overlay Service & Quick-Access HUD Controls (`OverlayService.kt`, `SettingsManager.kt`, `SettingsScreen.kt`, `ModulesScreen.kt`)
- **Logcat Overlay Stream**: Fixed `TYPE_LOGCAT` filtering in `OverlayService.kt` so live Android Logcat streams render properly without dropping regular non-script logs.
- **Trainer Overlay Control**: Added `isTrainerOverlayEnabled` setting (default `false`) and a toggle in `SettingsScreen.kt`. `trainerComposeView` is now strictly loaded only when explicitly enabled, eliminating unexpected popup trainer overlays on service start.
- **HUD Quick Toggles**: Added interactive header chips for `Script HUD`, `Frida HUD`, and `Logcat HUD` overlays directly in `ModulesScreen.kt`.

### Toolbox UI Densification & Reboot Controls (`FridaToolboxScreen.kt`, `SettingsScreen.kt`)
- **Toolbox Screen Redesign**: Compacted card paddings, introduced `ToolboxTileCard` quick action grids, and streamlined `PowerControlCard` into a low-profile device reboot control bar.
- **Soft & Full Reboot Dialogs**: Integrated choice of Soft Reboot (Zygote restart) or Full System Reboot upon Magisk module installation in `SettingsScreen.kt`.

### In-App Installer & Build Packaging
- Updated `versionCode = 131` and `versionName = "1.3.1"` in `app/build.gradle.kts` and `MagiskModule/module.prop`.
- Re-packed `MagiskModule/ReShift.zip` and updated `app/src/main/assets/ReShift.zip`.

---

## [1.3.0] - Non-Root Frida APK Patcher, Offset Solver, Capstone/Keystone ASM Engine, Native Memory Scanner, Runtime DEX Unpacker, IL2CPP Snapshot Diffing & Audit, LLM Power Management, Beginner Mode, Native Spoofer 2.0 & Security Hardening

### Autonomous AI Agent RE Tool-Calling, GBNF Grammar Decoding & `.rshift` Recipes (`AutonomousAgentEngine.kt`, `AgentToolExecutor.kt`, `AgentGbnfGrammars.kt`, `ReShiftRecipe.kt`, `ReShiftRecipeManager.kt`, `llama-bridge.cpp`)
- **Expanded `AgentTool` Suite**: Added 4 new reverse engineering tools alongside `QueryDb`, `ListModules`, and `InspectMemory`:
  - `DisassembleAt(module, rva, count)`: Hybrid Live Frida RPC + Static ELF ARM64 disassembly (`Arm64Disassembler` / `NativeAsmEngine`), Pseudo-C generation, and update-resilient prologue AOB signature extraction (wildcarding PC-relative `B`/`BL`/`ADRP`/`B.cond` immediates).
  - `FindXrefs(symbolOrString, module, maxResults)`: Multi-source cross-reference lookup across SQLite metadata (`il2cpp_dumper.db`), ELF symbols, native binary string literals, and live Frida RPC classes.
  - `RunAobScan(pattern, module, maxResults)`: Hybrid Live RPC (`start_aob_scan` / polling) with pure-Kotlin `StaticAobScanner` wildcard fallback over static ELF binaries.
  - `ApplyAndVerifyPatch(module, rva, patchBytesHex, name, targetArch)`: Architecture/alignment validation, atomic patching and verification via `PatchTransactionManager`, instruction disassembly diff, and persistence in `PatchRepository`.
- **GBNF Grammar-Constrained On-Device Decoding (`AgentGbnfGrammars.kt`, `llama-bridge.cpp`, `OnDeviceLlmEngine.kt`, `AdaptiveLlmRouter.kt`)**: Integrated `llama_sampler_init_grammar` with strict GBNF tool-call grammars to guarantee structurally valid JSON tool calls even on compact 1.5B–3B local GGUF models. Added smart prompt budgeting (`build_budgeted_prompt_tokens`) preserving chat turn headers and final directives, KV-cache prefix reuse (`cached_tokens`), serialized inference/teardown locking, and big.LITTLE prefill thread scaling.
- **Automatic LLM Memory Lifecycle (`ReShiftApp.kt`)**: Added `onTrimMemory()` and `onLowMemory()` hooks to automatically unload idle GGUF models (`unloadModelIfIdle`) when backgrounded, preventing LMKD kills when switching to heavy games.
- **ReAct Tool-Calling Loop & Auto-Pre-Recon**: Added structured ```tool_call``` JSON parsing (`AgentToolParser`), multi-round observation feedback prompts (`Il2CppAiAssistant.kt`), `AutonomousAgentState.EXECUTING_TOOLS`, and automatic ARM64 prologue disassembly pre-reconnaissance for targeted methods.
- **Versioned `.rshift` Recipe Bundles**: Automatically packages validated agent runs into SHA-256 integrity-verified `.rshift` JSON bundles containing target metadata, AOB signatures, verified patches, Frida JS scripts, and tool audit trails — with save, `/Download/ReShift_Recipes/` export, `FileProvider` sharing (`file_paths.xml`), JSON import, and AOB-resilient deterministic replay.
- **Agent Modal Power-User UI (`Il2CppScreen.kt` & `Il2CppViewModel.kt`)**: Added `RE Tools` stepper stage, `RE Tools` inspection tab with manual quick-runner (`Disasm`, `XREFs`, `AOB Scan`), `.rshift` Recipes manager tab (`Replay`, `Share .rshift`, `Import`, `Delete`), and one-tap `.rshift` save/share controls.
- **Unit Tests**: Added `AgentToolParserAndAobTest.kt`, `ReShiftRecipeTest.kt`, and `AgentGbnfGrammarsTest.kt` covering tool parsing, wildcard AOB scanning, ARM64 signature masking, `.rshift` serialization, SHA-256 tamper detection, and GBNF grammar validation.

### Multi-Arch Capstone/Keystone Disassembler & Inline Assembler (`NativeAsmEngine.kt`, `asm-engine-bridge.cpp`, `Arm64Disassembler.kt`, `PatchModels.kt`)
- **Native ASM Engine (`libreshift_asm.so`)**: Integrated **Capstone 5.0.3** (multi-arch disassembler) and **Keystone 0.9.2** (inline assembler) via CMake `FetchContent` supporting `ARM64`, `ARM32`, `Thumb-2`, `x86`, and `x86_64`, with JNI ProGuard keep rules in `proguard-rules.pro`.
- **Inline Assembly Patching UI (`MemoryInspectorScreen.kt` & `MemoryInspectorViewModel.kt`)**: Added `CreateInlineAsmPatchDialog` for writing human-readable assembly instructions directly into memory patches with live Keystone assembly and Capstone disassembly previews.
- **Unit Tests**: Added `NativeAsmEngineTest.kt`.

### Native Root Memory Scanner Daemon & Pointer-Chain Finder (`memscan-daemon.cpp`, `NativeMemoryScanner.kt`, `MemoryInspectorScreen.kt`, `MemoryInspectorViewModel.kt`)
- **Zero-Frida Stealth Memory Scanner (`libreshift_memscan.so`)**: Built a standalone C++17 PIE daemon using `process_vm_readv`/`process_vm_writev` executed via `su` for high-speed memory scanning without Frida injection.
- **Value Types, Scan Modes & Regions**: Supports `Int8`, `Int16`, `Int32`, `Int64`, `Float`, `Double`, and `XOR-32` encrypted value scans; Exact, Range, Unknown Initial, Changed, Unchanged, Increased, and Decreased refinement modes; region filtering (`Anonymous`, `Heap/Scudo`, `.so Data/BSS`, `All RW`), live value writing, and value freezing.
- **Pointer-Chain Finder & 5-Tab Inspector UI**: Added multi-level pointer-chain scanning with one-tap Frida snippet generation, process target selector bar, Koin DI wiring (`AppModule.kt`, `NavGraph.kt`), and refactored `MemoryInspectorScreen` into 5 tabs (`Value Scan`, `Pointers`, `AOB`, `Patches`, `Hooks`).
- **Unit Tests**: Added `NativeMemoryScannerTest.kt`.

### Live JNI `RegisterNatives` Auto-Mapper & Runtime DEX Unpacker (`jni_dex_unpacker.js`, `RuntimeUnpackRegistry.kt`, `DexDecompilerEngine.kt`, `DexParser.kt`, `DexDecompilerScreen.kt`, `DexDecompilerViewModel.kt`, `JsonMessageProcessor.kt`)
- **ART JNI & DEX Interception (`jni_dex_unpacker.js`)**: Intercepts ART `RegisterNatives` calls to map stripped JNI methods to exact `.so` + RVA offsets, and dumps dynamically loaded/decrypted DEX/CDEX payloads from `InMemoryDexClassLoader`, ART `DexFileLoader::OpenCommon`, and anonymous memory sweeps.
- **Live Decompiler Integration**: Added `RuntimeUnpackRegistry` and `JsonMessageProcessor` event ingestion (`jni_register_native`, `dex_unpacked`), in-memory `DexParser.parseDexBuffer()`, JNI symbol cross-linking, Capstone JNI disassembly, and one-tap JNI Frida hook generation.
- **LIVE Mode UI (`DexDecompilerScreen.kt`)**: Added `LIVE` mode (`RuntimeUnpackPanel`) alongside `DEX`/`ELF` with `JNI RegisterNatives` and `Unpacked DEXs` sub-tabs (`Trace JNI + Unpack`, `Pull DEX`, `Capstone Disasm`, `Hook JNI RVA`).
- **Unit Tests**: Added `RuntimeUnpackRegistryTest.kt`.

### IL2CPP / UE4 Snapshot Versioning, Diffing, Script Audit & Recipe Rebasing (`Il2CppSnapshotDiffEngine.kt`, `SnapshotDiffDialog.kt`, `Il2CppDatabaseHelper.kt`, `Il2CppViewModel.kt`, `Il2CppScreen.kt`)
- **SQLite Snapshot Persistence (DB v3)**: Added `il2cpp_snapshots` and `il2cpp_snapshot_classes` tables to `il2cpp_dumper.db` to save, list, load, and delete versioned metadata snapshots per package.
- **Metadata Diff Engine & Recipe Rebasing**: Added `Il2CppSnapshotDiffEngine` to compare snapshots (or baseline vs current dump) for added/removed/modified classes, shifted method RVAs, and shifted field offsets with byte deltas, plus `rebaseRecipe()` to automatically rebase `.rshift` recipes across game updates.
- **Script Offset Audit & 3-Tab Diff Dialog (`SnapshotDiffDialog.kt`)**: Added `SeniorSnapshotDiffDialog` with 3 tabs (`Snapshots`, `Diff Explorer`, `Script Audit`) to audit existing Frida scripts against updated dumps (`ScriptAuditReport`, `ScriptAuditFinding`, `ScriptAuditVerdict`) and trigger one-tap *"Resolve Broken with AI"* offset repair.
- **Unit Tests**: Added `Il2CppDiffAndRebaseTest.kt` and `Il2CppSnapshotDiffEngineTest.kt`.

### Elite Autonomous Offset Solver, Static ELF Analyzer & Function Fingerprinting (`EliteAutonomousOffsetSolver.kt`, `AuditOffsetResolutionPipeline.kt`, `ElfBinaryAnalyzer.kt`, `FunctionFingerprintEngine.kt`, `NativeBinaryContext.kt`)
- **3-Layer Deterministic Pre-LLM Offset Solver (`EliteAutonomousOffsetSolver.kt`)**: Resolves broken RVAs across UE4/UE5, IL2CPP, and native ARM64 game updates before invoking any LLM: (1) ±12-line JS context extraction (variable names, enclosing functions, C++ class hints, log tags, and argument signatures), (2) Spatial-Delta + Semantic Reflection DB Solver combining anchor shift hints with reflection metadata, and (3) 2-Hop ARM64 Call-Graph Solver (`String -> ADRP+ADD -> Wrapper -> BL Caller`).
- **Structured Offset Resolution Pipeline (`AuditOffsetResolutionPipeline.kt`)**: Connects Snapshot Diff Script Audit findings directly to the AI Agent's `OFFSET_RESOLUTION` mode using structured `AuditResolutionRequest`, spatial `AnchorShiftHint` medians, and verified `AuditResolutionResult` patching.
- **OOM-Safe Static ELF Binary Analyzer & Cached Context (`ElfBinaryAnalyzer.kt`, `NativeBinaryContext.kt`)**: Added a chunked 4 MB `RandomAccessFile` ELF32/ELF64 analyzer with `PT_LOAD` `p_vaddr`↔`p_offset` translation (including Android 16 KB page alignment), ARM64 `ADRP+ADD` string XREFs, `BL` call-site resolution, function prologue walkback, and cached UE4/UE5 Blueprint VM helper calibration.
- **Mini-BinDiff Structural Function Fingerprinting (`FunctionFingerprintEngine.kt`)**: Extracts compact relocation-invariant ARM64 function fingerprints (stack frame size, FP saves, call/branch counts, field offsets, instruction class sequences, referenced strings, and prologue AOB) to relocate stripped C++ functions after game updates.
- **Unit Tests**: Added `AuditOffsetResolutionPipelineTest.kt`.

### IL2CPP Dumper Mount-Namespace & JSON Stream Fixes (`ShellExecutor.kt` & `Il2CppViewModel.kt`)
- **Global Mount Namespace Root Access**: Enabled `Shell.FLAG_MOUNT_MASTER` in `libsu` (`ShellExecutor.kt`) plus explicit `shell.isRoot` verification and `su --mount-master -c` fallback so root commands can access isolated `/data/data/<targetPkg>/cache/` directories under Android App Data Isolation.
- **Fixed Infinite Loop on Partial Dumps**: Eliminated a `JsonReader` infinite loop (`MalformedJsonException: Unterminated string`) triggered when polling half-written `il2cpp_dump.json` files by reporting live file growth (`MB written`) during dumping, validating `il2cpp_done.flag` modification timestamps against inspection start time, breaking cleanly on `MalformedJsonException`/`EOFException`, and copying dumps via `cat` redirection to preserve ReShift's cache SELinux context.

### On-Device GGUF Atomic Downloader, Resume & Integrity Verification (`ModelDownloadService.kt`, `OnDeviceLlmEngine.kt`, `SettingsScreen.kt`)
- **Atomic `.part` Downloads & HTTP Range Resume**: `ModelDownloadService` now streams downloads into `*.gguf.part` with HTTP `Range` (`206 Partial Content`) resume support and only atomically promotes `.part` → `.gguf` after exact `Content-Length` and `GGUF` magic-header (`isValidGgufHeader`) verification.
- **Incomplete Download Detection & Live Progress UI**: Replaced the `> 1000` byte check in `SettingsScreen.kt` and `OnDeviceLlmEngine.listDownloadedModels()` with per-preset minimum size thresholds (`1.5B ≥ 850 MB`, `3B ≥ 1.5 GB`, `7B ≥ 3.8 GB`) and GGUF header checks; added live download progress bars, incomplete/aborted warnings, resume/re-download actions, and model deletion controls.

### Native Hardware Spoofer 2.0 PLT/GOT Hooking (`spoofer-native.cpp`, `DeviceProfile.kt`, `DeviceSpooferManager.kt`, `DeviceSpooferScreen.kt`, `FingerprintSpooferHook.kt`, `XposedInit.kt`, `LibXposedInit.kt`, `CMakeLists.txt`)
- **Active ByteHook Integration**: Integrated `com.bytedance:bytehook:1.0.10` via Android Prefab across all 4 ABIs (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) with idempotent hook installation (`install_native_hooks_once()`), lock-free atomic flags, and `std::optional<std::string>` returns in `get_spoofed_value()` to eliminate data races and UAF.
- **Expanded Native Hook Coverage**:
  - **System & Verified Boot Properties**: Hooked `__system_property_get`, `__system_property_read`, and `__system_property_read_callback`, including Verified Boot/security property spoofing (`ro.boot.verifiedbootstate=green`, `ro.boot.vbmeta.device_state=locked`).
  - **Native GPU Spoofing**: Hooked `glGetString`, `eglQueryString`, and `vkGetPhysicalDeviceProperties` with inferred Vulkan vendor IDs.
  - **`/proc`, Root Path & Kernel Hiding**: Hooked `openat`, `open`, `fopen`, `access`, and `uname` with raw syscall passthrough and `memfd_create` virtualized `/proc` fd masking.
- **Spoofer UI & Stealth Config Hardening**: Added `NATIVE SPOOFER 2.0 (C/C++ PLT/GOT)` toggles (`spoofNativeGpu`, `hideProcAndRoot`, `spoofVerifiedBoot`) in `DeviceProfile`, `FingerprintSpooferHook`, and `DeviceSpooferScreen`; synchronized `LibXposedInit` with `XposedInit.shouldSkipTarget()` system/WebView/self exclusion guards; restricted root config storage to `0600` under `/data/adb/reshift` and scrubbed legacy `/data/local/tmp` & `persist.reshift.*` property leaks in `DeviceSpooferManager` and `XposedInit`.

### Thread-Safe NDJSON & Unix Abstract Socket RPC Bridge (`RpcBridge.kt`, `rpc_handler.js`, `StealthConfigManager.kt`)
- **Unix Abstract Domain Socket IPC**: Added Linux Unix Abstract Domain Socket transport (`LocalSocket` `@<socketName>`) preferred over TCP `127.0.0.1:<port>` with automatic fallback and configurable stealth socket naming to eliminate TCP port conflicts and detection.
- **NDJSON Framing & Synchronization**: Replaced fixed 64 KB single-read socket buffering in `FridaRpcClient` with UTF-8 `BufferedReader.readLine()` / `BufferedWriter` NDJSON framing, `Gson` request serialization, `ReentrantLock`/coroutine `Mutex` synchronization, and `pendingData` chunk reassembly in `rpc_handler.js`.

### Reactive Logs, Logcat Filtering & Stalker Tracer Stability (`LogManager.kt`, `LogcatParser.kt`, `LogcatReader.kt`, `LogsScreen.kt`, `OverlayService.kt`, `MainActivity.kt`, `StalkerManager.kt`, `stalker_trace.js`)
- **Throttled `StateFlow` Log Pipeline**: Migrated `LogManager` to 120ms-throttled `StateFlow` streams (`logsFlow`, `fridaLogsFlow`, `logcatEntriesFlow`), updated `OverlayService` to collect flows reactively, and hardened `MainActivity` to start `OverlayService` via `startForegroundService()` on Android O+.
- **Strict Logcat Tag Isolation & Power-User Logs UI**: Restricted `LogcatParser` script-log forwarding to ReShift/Frida/our Zygisk loader (`ShaderCache`, `ReShiftZygisk`, `[Zygisk][<pkg>]`) to exclude foreign Zygisk/LSPosed modules. Added log level filter chips with counts, Regex search mode with syntax validation, and Pause/Resume snapshotting with pending-entry counters in `LogsScreen`.
- **Bounded Stalker Tracing (`stalker_trace.js` v1.1 & `StalkerManager.kt`)**: Added bounded per-flush event queues (`MAX_EVENTS_PER_FLUSH = 100`), depth caps (`MAX_TRACKED_DEPTH = 24`), proper `tracedThreadId` unfollowing/timer cleanup, synchronized state locking, and bounded call-tree display limits (`MAX_CALL_TREE_NODES = 150`).

### Keystore Encryption Hardening (`EncryptionManager.kt` & `SettingsManager.kt`)
- **Removed Silent Plaintext Fallback**: `EncryptionManager.encrypt()` and `decrypt()` now throw `SecurityException` on missing initialization or keystore/cipher errors instead of silently returning plaintext/ciphertext, complemented by `decryptOrNull()` for explicit fault-tolerant reads.
- **Strict API Key Protection**: Updated `SettingsManager` to check keystore availability dynamically and refuse plaintext persistence for sensitive secrets such as `geminiApiKey`.

### Zygisk, Frida Server & Magisk Module Hardening (`FridaManager.kt`, `ZygiskManager.kt`, `ZygiskSettingsScreen.kt`, `MagiskModule/post-fs-data.sh`, `MagiskModule/service.sh`, `ReShift.zip`)
- **Localhost-Only Frida Server & Android 16+ Compatibility**: Hardened `MagiskModule/service.sh` and `FridaManager.kt` to bind `frida-server` exclusively to `127.0.0.1`, added `-P` (`--disable-preload`) and `-C` (`--ignore-crashes`) flags for Android 16+ stability, post-bind socket verification, and dynamic RPC port preamble injection.
- **Stealth Mode Isolation (`post-fs-data.sh` & `service.sh`)**: Locked `/data/adb/reshift` directories to `0700` and configs to `0600`, and automatically scrubbed legacy `/data/local/tmp` Frida artifacts whenever `STEALTH_MODE=1` is active.
- **Zygisk Module & Staging Hardening**: Added `DLCLOSE_MODULE_LIBRARY` for non-target processes, `stat()` inode deduplication (`is_same_inode`), owner-only `0700`/`0600` permissions with SELinux context preservation, per-package stealth tags (`.sc_<tag>.dat` / `libsc_<tag>.config.so`), console-to-logcat bridging, stale boot-file cleanup, and a live `Auto-Save Active` indicator in `ZygiskSettingsScreen`.
- **In-App Installer & Build Packaging**: Rebuilt `arm64-v8a` and `armeabi-v7a` Zygisk binaries, synchronized `app/src/main/assets/ReShift.zip` with `MagiskModule/ReShift.zip`, switched `llama.cpp` CMake `FetchContent` to the `b3600.tar.gz` release archive, enabled Release CMake builds for all 4 native targets (`reshift_llama`, `reshift_spoofer_native`, `reshift_asm`, `reshift_memscan`), bumped app & Magisk module versions to `1.3.0` (`versionCode = 130`), and resolved merge conflict markers in `README.md`.

### JS Asset Deduplication (`AssetScriptResolver.kt`)
- **Single Source of Truth**: Consolidated the newest versions of `UE4_DUMP.js`, `rpc_handler.js`, `Universal_IL2CPP_Dumper_v2.js`, and `memory_dumper.js` under `app/src/main/assets/ReShiftModules/DEVELOPMENT/` and removed the 4 duplicate root copies.
- **Unified Asset Lookup**: Added `AssetScriptResolver` and wired it into `MultiScriptLoader.kt`, `AdvancedFridaScreen.kt`, and `Il2CppViewModel.kt`.

### Non-Root Frida APK Patcher & Split APK/XAPK Bundler (`FridaApkPatcherEngine.kt`, `ElfDtNeededPatcher.kt`, `AxmlManifestPatcher.kt`, `DexGadgetLoaderGenerator.kt`, `ApkSignerHelper.kt`, `SplitApkInstaller.kt`, `FridaPatcherScreen.kt`, `FridaPatcherViewModel.kt`, `AndroidManifest.xml`, `NavGraph.kt`)
- **Pure-Kotlin ELF `DT_NEEDED` Injector (`ElfDtNeededPatcher.kt`)**: Embeds `libfrida-gadget.so` (or stealth-renamed `.so` libraries) directly into ELF32/ELF64 native libraries without external `patchelf` or `LIEF`, using a two-tier strategy: In-Place Zero-Relocation (`IN_PLACE`) and Universal Segment Append (`SEGMENT_APPEND`).
- **Binary Manifest Patcher & DEX Loader Fallback (`AxmlManifestPatcher.kt`, `DexGadgetLoaderGenerator.kt`)**: Parses and patches binary AXML (`AndroidManifest.xml`) to ensure `INTERNET` permission, `debuggable`, `extractNativeLibs`, and `<provider>` injection; automatically generates a minimal Dalvik DEX v035 `GadgetInitProvider` (`ContentProvider`) calling `System.loadLibrary()` for pure Java/Kotlin APKs that contain no native `.so` libraries.
- **Frida Gadget Orchestration & Stealth Packaging (`FridaApkPatcherEngine.kt`)**: Supports single APKs, installed Split-APK apps, and `.xapk`/`.apks` bundles; configurable Gadget interaction modes (`Listen`, `Connect`, `Embedded Script`, `Script Dir`), `onLoad` (`wait`/`resume`), JS runtime (`Auto`/`QuickJS`/`V8`), port conflict handling, stealth library/config name randomization, multi-script bundling, and direct Gadget downloads (`.xz`/`.gz` decompression via `org.tukaani:xz:1.13`) from Official Frida, Florida, StrongR, RusFrida, or custom repos/URLs.
- **APK Signing v1/v2/v3 & Atomic Split Installer (`ApkSignerHelper.kt`, `SplitApkInstaller.kt`)**: Integrated `com.android.tools.build:apksig:9.5.3` with custom keystore and automatic debug signing support, plus atomic multi-APK `PackageInstaller.Session` installation via `SplitInstallResultReceiver`.
- **Dedicated Patcher UI & Unit Tests**: Added `Frida APK Patcher` navigation route (`FridaPatcherScreen` & `FridaPatcherViewModel`) accessible from `FridaToolboxScreen`, and added `FridaApkPatcherTest.kt`.

### On-Device LLM Hardware Profiler & Power Management (`DeviceHardwareProfiler.kt`, `LlmPowerConfig.kt`, `LlmPowerManagementDialog.kt`, `SettingsViewModel.kt`, `SettingsScreen.kt`, `OnDeviceLlmEngine.kt`)
- **SoC, Core Topology & Thermal Probing (`DeviceHardwareProfiler.kt`)**: Probes device SoC, prime/performance/efficiency core topology, ARM SIMD capabilities (`DotProd`, `FP16`, `I8MM`), RAM tier, Vulkan GPU offload support, battery temperature, and Android thermal status to compute hardware-calibrated recommendations.
- **Power Profiles & Fine-Grained Tuning (`LlmPowerConfig.kt`, `LlmPowerManagementDialog.kt`)**: Added 6 power profiles (`Auto`, `Eco`, `Balanced`, `Performance`, `Ultra`, `Custom`), configurable KV-cache quantization (`KvCacheQuantType`), CPU affinity modes (`CpuAffinityMode`), thermal guard policies (`ThermalGuardPolicy`), thread/context/batch controls, GBNF grammar toggle, and live on-device model RAM unloading in `SettingsViewModel` and `SettingsScreen`.

### Beginner Mode, Guided Onboarding Wizard & Contextual Help (`OnboardingWizardDialog.kt`, `BeginnerHelpComponents.kt`, `MainActivity.kt`, `StatusScreen.kt`, `AppsScreen.kt`, `AppDetailsScreen.kt`, `ModulesScreen.kt`, `FridaToolboxScreen.kt`, `SettingsScreen.kt`, `LaunchParameterComponents.kt`)
- **4-Step Guided Onboarding Wizard (`OnboardingWizardDialog.kt`)**: Guides first-time users through Beginner vs Expert mode selection, Root/Module/Frida readiness checks, one-tap Frida server startup, and quick-launch destinations (`Home`, `Settings`, `Memory Inspector`, `IL2CPP Inspector`), with a "Re-open Guided Setup Assistant" action in Settings.
- **Beginner Mode & Contextual Help Sheets (`BeginnerHelpComponents.kt`)**: Added reactive `beginnerModeFlow`, `ModeSwitchPill`, `BeginnerQuickActionsSection` on `StatusScreen`, simplified app/module views (`AppsScreen`, `ModulesScreen`), collapsible optional launch parameters (`LaunchParameterComponents.kt`), and `HelpInfoButton` (`?`) Material 3 bottom sheets (`ReShiftHelpTopics`) explaining SELinux, ptrace, Stealth Mode, Execution Mode, and launch flags.

### Frida CodeShare JSON API, Server Search & Browser Overhaul (`CodeShareApiService.kt`, `CodeShareBrowserScreen.kt`)
- **Official JSON API & Caching (`CodeShareApiService.kt`)**: Migrated catalog fetching to Frida CodeShare's JSON API (`/api/projects/popular`, `/api/projects/search`) with 5-minute in-memory catalog caching, project detail caching, and automatic HTML `/browse` fallback.
- **Enhanced Browser UI (`CodeShareBrowserScreen.kt`)**: Added live server-side search, sorting (`Latest`, `Popular`, `A–Z`), Frida version compatibility metadata, imported status tracking, and streamlined script preview/import.

### Built-in Module & Script Updates (`RP_GRAND.js`, `UE4_DUMP.js`)
- **RP GRAND MOBILE (`RP_GRAND.js` v1.2)**: Updated offsets for Game v113 / 232, added `AHUD::PlayerOwner` fallback for local player/controller resolution, `AMainVehicle::ActivateNitro` with `UMainLuaState::ActivateNitro` fallback, `FGearVehicle::mEngine` torque/RPM tuning, `ToggleDebugCamera`, and `SetMovementMode` fly support.
- **Universal UE4 / UE5 Dumper (`UE4_DUMP.js`)**: Improved `/proc/self/cmdline` package ID detection and dual-protocol IPC status/batch emission.

---

## [1.2.1] - Settings Screen Layout Fixes & Maintenance

### Settings UI & Layout Fixes (`SettingsScreen.kt`)
- **AI Engine Chips Layout**: Replaced `LazyRow` container with responsive `FlowRow` for AI Provider selection (`Gemini Cloud`, `Ollama (127.0.0.1 / PC)`, `On-Device GGUF (Mobile)`) to eliminate horizontal clipping on narrow/portrait mobile screens inside cards.
- **Gemini Model Choice Chips**: Converted fixed `Row` container to `FlowRow` with `maxLines = 1` for Gemini Model selection chips (`Gemini 3.8 Flash`, `Gemini 3.6 Flash`, `3.5 Flash Lite`) to prevent unnatural line wrapping inside chip labels (`Gemini 3.6\nFlash`).

### App Update Dialog & Up-To-Date Feedback (`UpdateManager.kt` & `AppUpdateDialog.kt`)
- **Up-To-Date Confirmation Dialog**: Added explicit `UpdateState.UpToDate` handling for manual update checks triggered from Settings. When clicking "Check for Updates" and running the latest version, a dialog now appears with a `SuccessGreen` checkmark, stating *"ReShift is up to date!"*.
- **Manual vs Background Check Disambiguation**: Introduced `isManual` flag in `checkForUpdates()` so background startup checks stay silent when up to date, while manual checks in Settings provide instant visual dialog feedback.

### Build & Versioning
- **Version Bump**: Updated `versionCode` to `121` and `versionName` to `1.2.1` in `app/build.gradle.kts`.

---

## [1.2.0] - Universal UE4/UE5 Dumper, KernelSU Next & Performance Overhaul

### Universal UE4 / UE5 Dumper Integration (`assets/UE4_DUMP.js`)
- **Engine Selection (`DumperEngine`)**: Added dual dumper engine support allowing seamless switching between Unity IL2CPP (`il2cpp_inspector_dumper.js`) and Unreal Engine 4/5 (`assets/UE4_DUMP.js`).
- **In-Memory SDK Extraction**: High-speed traversal of `GUObjectArray`, `GNames` / `FNamePool`, `UClass`, `UScriptStruct`, `UFunction` (with RVA offsets calculation), `UProperty`/`FProperty`, and `UEnum` directly from memory.
- **Engine Version Compatibility**: Dynamic memory structure adaptation handling Unreal Engine 4.18 up to 5.4+ (including UE 4.25+ `FProperty` shift and `FNamePool` offset structures).
- **Dual-Stream SQLite Cache**: Streaming batch RPC protocol (`UE4_RPC_STREAM_BATCH`) syncing dumped objects directly into `il2cpp_dumper.db` SQLite repository for rapid search, filtering, and offline inspection.
- **Frida Toolbox & Inspector UI**: Dedicated "UE4 Dumper" Action Card in Frida Toolbox, dynamic top bar title ("UE4 / UE5 Inspector" vs "IL2CPP Inspector"), Engine badge in metrics banner, and Engine selection chips in Control Center with "NEW" badge.

### Pure Kotlin DEX & ELF Inspector Engine (`DexDecompilerEngine.kt`)
- **Pure Kotlin DEX Parser (`DexParser.kt`)**: Zero-dependency parser for Android Dalvik Executable (`.dex`) files & multi-DEX APKs (`classes.dex`, `classes2.dex`, etc.). Extracts Class Descriptors, Superclasses, Method signatures, Access flags, Fields, String/Type/Proto pools, and Cross-References (XREFs).
- **Pure Kotlin ELF Parser (`ElfParser.kt`)**: Native Shared Library (`.so`) parser supporting both 32-bit (ELF32) and 64-bit (ELF64) binaries. Extracts ELF headers, Section headers (`.text`, `.rodata`, `.dynsym`, `.symtab`), dynamic symbols, export/import function offsets, and PLT/GOT tables.
- **Disassembly & Scripting Automation (`Arm64Disassembler.kt` & `HexDumpEngine.kt`)**: Integrated ARM64 opcode disassembly, Hex Dump viewer, and automated generator for Pseudo-C code, radare2 (`r2frida`) CLI commands (`pdf`, `axt`, `axf`, `px`), and Ghidra scripts.
- **Interactive Inspection UI (`MemoryInspectorScreen.kt`)**: Interactive nested package tree hierarchy (`DexPackageTree`), instant search/filter toolbar across DEX classes and ELF symbols, offset hex dumper, and live package decompiler interface.

### Xposed Hardware Spoofer Engine (`DeviceSpooferManager.kt` & `FingerprintSpooferHook.kt`)
- **Multi-Layer Fingerprint Hooking (`FingerprintSpooferHook.kt`)**: Low-level Xposed/LSPosed hooks intercepting `android.os.Build` constants (`BOARD`, `BOOTLOADER`, `BRAND`, `DEVICE`, `DISPLAY`, `FINGERPRINT`, `HARDWARE`, `MANUFACTURER`, `MODEL`, `PRODUCT`, `SERIAL`, etc.), `SystemProperties.get()`, `Settings.Secure.android_id`, and `WifiInfo`/`TelephonyManager` identifiers.
- **Native JNI & Shell Command Hooking (`spoofer-native.cpp` & `SpoofedProcess`)**: C/C++ native library (`reshift_spoofer_native`) intercepting `__system_property_get` / `__system_property_read` in NDK native runtime. Hooks `Runtime.exec()` and `ProcessBuilder` via dummy `SpoofedProcess` streams to return spoofed outputs for `getprop` shell executions and `/proc/cpuinfo` / `/proc/version` file reads.
- **Profile Management & GUI Control (`DeviceSpooferScreen.kt`)**: Full GUI dashboard with pre-configured device presets (Pixel 8 Pro, Galaxy S24 Ultra, ROG Phone 8, Xiaomi 14 Pro, Custom/Randomized), per-package targeting, persistent JSON configuration (`spoofer_config.json`), and live LSPosed / KernelSU profile synchronization.

### Frida Launch & Timeout Fixes
- **Parallel Co-Launcher Helper**: Fires a parallel launcher intent (`monkey`) 600ms after Frida `-f` spawn starts to wake up Android ActivityManager and eliminate spawn timeouts.
- **Auto-Attach Fallback**: Detects spawn timeouts in stderr, verifies target process PID, and automatically connects via `attachToRunningProcess`.

### Inspector Control & Reset
- **Dynamic Stop Button**: "Launch & Inspect" transforms into a prominent red "Stop Inspection" button when dumping is active.
- **Clear All Button**: Added one-tap reset button to stop inspection, clear SQLite database cache for the target package, and reset search filters and status messages.

### Layout & UI Bugfixes
- **2-Row Action Controls**: Redesigned Action Controls to prevent button squeezing and horizontal text wrapping:
  - Row 1 (Full Width): Primary button (`Launch & Inspect` / `Stop Inspection`).
  - Row 2 (50%/50% Split): Secondary buttons (`Cached Dump` & `Clear All`).

### Root Module Status & Badges (Home Screen & Settings)
- **KernelSU Next Detection**: Added specific detection and display labels for KernelSU Next (`KernelSU Next Module`), Magisk, KernelSU, and APatch.
- **Status Badges**: Added `(latest)` badge for up-to-date modules and `(need update)` badge for pending updates, rendered directly under the version number in the System Environment card.

### Performance Optimization (100x Faster Settings)
- **Batched Root Shell Commands**: Consolidated status and module queries into single-line batched root shell executions.
- **Cached Root Detection**: Cached `getRootType()` and optimized detection into a single-line shell check.
- **Asynchronous IO**: Moved all system & module status loading to `Dispatchers.IO`, making the Settings screen open instantly with zero UI freezes or ANRs.

### App Force-Close ("Close") in 3-Dots Menus
- **Root Force Close**: Added "Close" option in 3-dots top bar dropdown menus across all main screens (Home, Apps, Inspector, Modules, Logs) for immediate root force-stop (`am force-stop`, `pkill -9`, `kill -9`) of active target applications.

### System Boot Sequence (Splash Animation)
- **Interactive Cold-Start Boot Animation (`ReShiftBootAnimation.kt`)**: Displays a high-tech cyberpunk splash animation with glowing rotating orbit rings, pulsing ReShift brand logo badge, and animated progress bar on cold start.
- **Live Boot Checks**: Sequentially checks Root Access, Repositories, Root Module installation status, and Frida Core Engine, smoothly fading into the main dashboard upon completion.

### Code Refactoring & Memory Leak Fixes
- **C++ Native Memory & KV Cache Lifecycle (`OnDeviceLlmEngine.kt` & `llama-bridge.cpp`)**:
  - Implemented `AutoCloseable` interface and JVM `finalize()` fallback guard on `OnDeviceLlmEngine` to guarantee `nativeFreeModel()` execution and prevent native RAM leaks upon ViewModel teardown or garbage collection.
  - Added explicit `llama_kv_cache_clear()` calls prior to token generation in `llama-bridge.cpp` to prevent KV cache context pollution across consecutive inference queries.
- **Coroutines & Non-Blocking I/O (`FridaManager.kt`)**:
  - Replaced all synchronous blocking `Thread.sleep()` calls (1000ms, 2000ms, 600ms, 1500ms) across process spawn and attach routines with non-blocking coroutine `delay()` calls.
  - Converted background watcher threads to structured coroutine scopes (`scope.launch(Dispatchers.IO)`).
- **Dead Code & Unused Parameter Cleanup**:
  - Processed `candidateScript` in `Il2CppAiAssistant.getSeniorTemplateScript()` to embed user/candidate base scripts directly into template headers.
  - Wired `scripts`, `pkg`, and `mode` parameters in `FridaManager.executeMultipleScripts()` to delegate directly to `MultiScriptLoader`.
  - Exposed `getClassWithAncestors()` in `Il2CppRepository` and `Il2CppViewModel` (`getClassHierarchy()`) for class inheritance inspection.
- **SQLite JSON Parsing & Query Optimization (`Il2CppDatabaseHelper.kt`)**:
  - Implemented `parseJsonList()` helper with fast checks for `null`, empty, and `"[]"` strings to bypass expensive Gson reflection calls on empty method/field arrays.
  - Consolidated duplicate cursor row mapping into `extractClassFromCursor()`, removing 100+ lines of redundant database code and accelerating SQLite metadata queries.

---

## [1.1.1] - Maintenance & Engine Upgrades

### Frida Engine & Binaries Upgrade
- **Frida v17.18.0 Upgrade**:
  - Updated bundled Magisk/KernelSU/APatch module binaries (`frida-server`, `frida-inject`, `frida-gadget.so`) from 17.16.4 to **17.18.0**.
  - Synchronized embedded app assets (`app/src/main/assets/ReShift.zip`) to bundle Frida 17.18.0 natively for direct in-app module installations.
  - Updated `module.prop` and version metadata.

### Launcher & Manifest Fixes
- **Duplicate App Icon Fix**:
  - Resolved double launcher icon issue when running `./gradlew installRelease`.
  - Removed duplicate `LAUNCHER` intent filter from `MainActivity` in `AndroidManifest.xml`.
  - Unified app launcher management exclusively through `.LauncherDefault` and `.LauncherMasked` activity aliases for stealth icon masking.

### LLM Model Restoration Enhancements
- **Enhanced GGUF Restoration Path Search**:
  - Upgraded `restoreGgufModelsFromDownloads` in `SettingsViewModel.kt` to dynamically resolve `/Download` and `/Downloads` directories using official `Environment` APIs.
  - Resolved Android Lint warning regarding hardcoded `/sdcard/` paths.

---

## [1.1.0] - Design System & Feature Overhaul

### Unified Design System & UI/UX Redesign
- **Design System Tokens (`ui/theme/` & `ui/components/CommonUI.kt`)**:
  - **Standardized Shape Tokens**: Established `ReShiftCardShape` (`16.dp`), `ReShiftDialogShape` (`20.dp`), `ReShiftButtonShape` (`12.dp`), `ReShiftChipShape` (`8.dp`), and `ReShiftBadgeShape` (`6.dp`).
  - **Semantic Color Tokens**: Added unified status colors in `Color.kt` (`SuccessGreen`, `ErrorRed`, `WarningOrange`, `InfoBlue`, `PurpleAccent`, `CyanAccent`).
  - **Brand TopAppBar (`ReShiftTopAppBar`)**: Standardized top app bar with `"RE"` + `"SHIFT"` brand mark and active status dot on main screens, and clean back navigation on detail screens.
  - **Reusable Components**:
    - `ReShiftCard`: Unified card wrapper with consistent padding, shape, and border tokens across all screens.
    - `SectionHeader`: Bold uppercased section headers with uniform typography and letter spacing (`1.2.sp`).
    - `StatusBadge` & `StatusRow`: Standardized key-value indicators and status pills.
    - `BadgePill`: High-tech monospace code and type badges.
- **Complete Screen Harmonization**:
  - Refactored all 17 screens and sub-screens (`StatusScreen`, `AppsScreen`, `ModulesScreen`, `LogsScreen`, `SettingsScreen`, `FridaToolboxScreen`, `Il2CppScreen`, `MemoryInspectorScreen`, `ZygiskSettingsScreen`, `StalkerToolboxScreen`, `AdvancedFridaScreen`, `AppDetailsScreen`, `ModuleDetailsScreen`, `ScriptEditorScreen`, `RepoBrowserScreen`, `CodeShareBrowserScreen`, `AssetBrowserScreen`).
  - Standardized all application dialogs (`AppUpdateDialog`, `CommunityDialog`, `AppPickerDialog`, `MemoryDumpDialog`, `MemoryWriteDialog`, etc.).

---

### IL2CPP Inspector (Unity Game Reverse Engineering)
- **Metadata Dumping & SQLite Caching**:
  - Native dump extraction from `libil2cpp.so` and `global-metadata.dat`.
  - Automatic persistent SQLite caching in `il2cpp_dumper.db` for instant reloads and offline analysis.
- **Dashboard Overview Metrics Banner**:
  - Real-time display of total parsed C# classes, active target application, and database engine status.
- **Unified Control Center**:
  - Target application picker with app icon preview and package details.
  - Configurable Frida injection delay slider (0 to 30 seconds) with quick preset chips (`0s`, `3s`, `5s`, `7s`, `10s`, `15s`, `20s`).
  - Actions for *Launch & Inspect* and *Cached Dump* loading.
- **Search & Filter Toolbar**:
  - Real-time text search across class names, namespaces, methods, fields, and RVA offsets.
  - Type filter chips: `All`, `Classes`, `Structs`, `Interfaces`, `Enums`.
  - `Prune DB`: One-click database cleaning to eliminate noise and compiler-generated internal entries.
- **Interactive Class Cards & Multi-Tab Details**:
  - Color-accented class headers (Green = Class, Blue = Interface, Purple = Struct, Orange = Enum).
  - Quick actions per class: Copy C# pseudocode stub, Hook All Methods, and expand/collapse details.
  - **Tab 1: Methods**:
    - Displays method name, return type badge, parameters, RVA offset, and pointer address.
    - Inner filter options (`All`, `With Offset`, `Getters/Setters`).
    - Quick actions: `HOOK` code snippet generator, copy offset to clipboard, and AI Assistant trigger.
  - **Tab 2: Fields**:
    - Displays field type, field name, and memory offset badge.
  - **Tab 3: Properties**:
    - Displays declared C# properties with `{ get; set; }` badges.
  - **Tab 4: C# Code View**:
    - Renders auto-generated C# pseudocode stubs in a high-tech dual-scrolling code preview with line numbers and one-click copy.
- **Export Capabilities**:
  - Export full metadata dumps as structured JSON or C# Header files (`.cs`).

---

### ReShift Autonomous AI Agent & LLM Engine
- **Multi-Provider LLM Support**:
  - **Gemini Cloud**: Integrates Gemini 3.6 Flash and 3.5 Flash Lite via Google Gemini API.
  - **Ollama Server**: Connects to local/network Ollama instances (`http://127.0.0.1:11434` or PC IP).
  - **On-Device GGUF (Local Inference)**: Executes GGUF models directly on the phone via JNI `libreshift_llama.so` C++ backend.
  - Preset models: Qwen 2.5 Coder 1.5B Instruct, Qwen 2.5 Coder 3B Instruct (Uncensored), and Qwen 2.5 Coder 7B Instruct (Uncensored).
- **GGUF Backup & Restore**:
  - Flexible, case-insensitive, recursive search across `/Download`, `/Downloads`, and subfolders (e.g., `RESHIFT_LLM_MODELS`, `ReShift_LLM_Models`).
  - Root Shell (`su`) `find` and `cp` fallbacks for 100% reliable model restoration under Scoped Storage restrictions on Android 10+.
- **Autonomous Closed-Loop Reverse Engineering Agent**:
  - **Full-Screen Agent Interface**: Complete orchestration modal with live execution tracking.
  - **Telemetry & Hardware Dashboard**: Displays free RAM, total RAM, inference latency (ms), and toggles between CPU NEON and Vulkan GPU acceleration.
  - **Goal Presets & Custom Instructions**: One-tap goal setup (`Anti-Cheat Bypass`, `God Mode & HP`, `Unlimited Money`) or custom reverse engineering instructions.
  - **Live Generator Stream**: Dual-scrolling code view showing live token generation in real time.
  - **Visual Process-Timeline Stepper**: Highlights current loop stage (`Build Prompt` ➔ `Inference` ➔ `Pre-Audit` ➔ `Inject` ➔ `Dual-Stream Monitor` ➔ `Success/Repair`).
  - **Multi-Tab Inspection Suite**:
    - *Terminal Log*: Color-coded step-by-step agent activity log.
    - *Frida Console*: Live runtime output and console logs from Frida script execution.
    - *sql.db AST Context*: Inspection of SQLite metadata queried by the agent.
  - **Interactive User Evaluation Loop**:
    - Modal decision pop-up asking if the reverse engineering goal was achieved in-game.
    - Prominent YES/NO actions with optional prompt refinement input for iterative self-correction.
  - **Agent Configuration**:
    - Execution mode selection (`Auto`, `Spawn (-f)`, `Attach (-n)`).
    - Adjustable injection delay slider (0 to 60 seconds).
    - Optional Cloud Static Analysis Validation.
