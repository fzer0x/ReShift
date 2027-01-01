# ReShift

<p align="center">
  <img src="https://img.shields.io/badge/Version-1.3.0-00E5FF?style=for-the-badge" alt="Version 1.3.0">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B%20%7C%20Android%2016%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose%20M3-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin Compose">
  <img src="https://img.shields.io/badge/Native-C%2B%2B17%20%7C%20llama.cpp%20%7C%20Capstone%20%7C%20Keystone-00599C?style=for-the-badge&logo=cplusplus&logoColor=white" alt="C++ Native">
</p>

**ReShift** is an advanced, mobile-first Android security research, dynamic instrumentation, and reverse engineering suite built with Jetpack Compose Material 3. It unifies **Frida** (Root, Zygisk & Non-Root Gadget Patching), **On-Device GGUF AI Inference** (`llama.cpp` with GBNF grammar-constrained tool calling), **Capstone/Keystone Multi-Arch Assembly**, **Zero-Frida Root Memory Scanning**, **UE4/UE5 & Unity IL2CPP Inspection**, **Runtime DEX Unpacking**, and **Anti-Detection Stealth Mechanics** in one cohesive app.

<p align="center">
  <img src="screenshot-1.jpg" width="350" alt="ReShift Screenshot">
</p>

---

## Key Features & Capabilities

### 🧩 Non-Root Frida APK Patcher
Instrument apps even without root access:
- **Automated Gadget Injection**: Unpacks target APKs, injects `libfrida-gadget.so` and custom configuration/scripts across supported ABIs, and patches entry points automatically.
- **On-Device APK Re-Signing**: Built-in `apksig` signing pipeline producing installable patched APKs ready for immediate testing.

---

### 🤖 Autonomous AI Agent, RE Tool-Calling & `.rshift` Recipes
Closed-loop, AI-driven reverse engineering directly on your Android device:
- **Multi-Provider LLM Engine**:
  - **On-Device GGUF (`libreshift_llama.so`)**: Local inference via `llama.cpp` (CPU NEON & Vulkan GPU) with Qwen 2.5 Coder 1.5B / 3B / 7B presets, smart prompt budgeting, KV-cache prefix reuse, and automatic memory unload (`onTrimMemory`) to prevent LMKD kills.
  - **Cloud & LAN Providers**: Google Gemini API and self-hosted Ollama servers.
- **GBNF Grammar-Constrained Tool Calling**: Enforces structurally valid JSON tool calls even on compact 1.5B–3B on-device models.
- **Expanded Reverse Engineering Tool Suite**:
  - `DisassembleAt`: Hybrid live Frida RPC + static ELF ARM64 disassembly, Pseudo-C generation, and update-resilient prologue AOB signature extraction.
  - `FindXrefs`: Multi-source cross-reference lookup across SQLite metadata (`il2cpp_dumper.db`), ELF symbols, binary strings, and live Frida classes.
  - `RunAobScan`: Live RPC + pure-Kotlin wildcard AOB scanning over static ELF binaries.
  - `ApplyAndVerifyPatch`: Architecture/alignment-validated atomic patching with disassembly diff verification.
- **Versioned `.rshift` Recipe Bundles**: Packages validated agent runs into SHA-256 integrity-verified `.rshift` JSON bundles (target metadata, AOB signatures, verified patches, Frida scripts, and audit trail) with export, share, import, and AOB-resilient deterministic replay.
- **LLM Power Management**: Live RAM/latency telemetry, big.LITTLE prefill thread tuning, and configurable power/memory profiles.

---

### ⚙️ Multi-Arch Capstone / Keystone ASM Engine (`libreshift_asm.so`)
Full native disassembly and inline assembly patching on-device:
- **Multi-Architecture Support**: Powered by **Capstone 5.0.3** and **Keystone 0.9.2** for `ARM64`, `ARM32`, `Thumb-2`, `x86`, and `x86_64`.
- **Inline Assembly Patching UI**: Write human-readable assembly instructions directly in the Memory Inspector with live Keystone encoding and Capstone disassembly previews.

---

### 🧠 Native Root Memory Scanner Daemon & Pointer-Chain Finder (`libreshift_memscan.so`)
High-speed, stealthy memory analysis without Frida injection:
- **Zero-Frida C++17 PIE Daemon**: Direct `process_vm_readv` / `process_vm_writev` scanning via `su` for minimal detection surface.
- **Rich Scan Modes & Pointer Chains**: Exact, range, changed/unchanged, increased/decreased scans across integer/float/string/AOB types, plus multi-level pointer-chain resolution.

---

### 🎮 Universal UE4 / UE5 Dumper, Unity IL2CPP Inspector & Snapshot Diffing
Deep metadata extraction and version-to-version diffing for mobile games:
- **Dual Dumper Engine**: Seamlessly switch between **Unity IL2CPP** (`libil2cpp.so` / `global-metadata.dat`) and **Unreal Engine 4.18 – 5.4+** (`GUObjectArray`, `GNames`/`FNamePool`, `UClass`, `UFunction` RVAs, `UProperty`/`FProperty`, `UEnum`).
- **SQLite Caching (`il2cpp_dumper.db`)**: Persistent offline storage, instant search/filtering (`Classes`, `Structs`, `Interfaces`, `Enums`), one-click DB pruning, C# pseudocode view, and JSON / `.cs` header export.
- **Snapshot Diffing & Audit**: Compare IL2CPP dumps across game updates to instantly spot changed offsets, added/removed methods, and field shifts, paired with the **Elite Offset Solver**.

---

### 🔍 Pure Kotlin DEX / ELF Inspector & Runtime DEX Unpacker
Static and dynamic bytecode/native binary inspection:
- **Runtime DEX Unpacker**: Dumps decrypted/in-memory DEX payloads from packed or protected apps at runtime.
- **Zero-Dependency DEX & ELF Parsers**: Inspect multi-DEX APKs (classes, methods, fields, strings, XREFs) and ELF32/ELF64 `.so` libraries (sections, `.dynsym`/`.symtab`, exports/imports, PLT/GOT).
- **Scripting & Disassembly Helpers**: Built-in Hex Dump viewer, Pseudo-C generator, and automated `r2frida` / Ghidra snippet export.

---

### 🌐 Frida CodeShare Browser & Script Hub
Discover, preview, and import community & built-in Frida scripts effortlessly:
- **Upgraded CodeShare Browser**: Powered by the official Frida CodeShare JSON API with 5-minute caching, full script descriptions, **`Latest` / `Popular` / `A–Z`** sorting, one-tap topic filters (`Android`, `SSL Pinning`, `Root / JB`, `Crypto`, `Flutter`, `iOS`), server-side **deep source-code search**, `Imported` badges, and rich monospace code previews.
- **Unified Built-in Module Catalog**: Curated development and game modules, featuring the extensive **[Frida-Toolkit](https://github.com/Ishanoshada/Frida-Toolkit)** collection by [@Ishanoshada](https://github.com/Ishanoshada) (860+ instrumentation scripts across 28 categories).

---

### 🛡️ Native Hardware & Fingerprint Spoofer 2.0
Multi-layer identity masking via Xposed/LSPosed and native NDK hooks:
- **Java & Native Hooking (`libreshift_spoofer_native.so`)**: Spoofs `android.os.Build`, `SystemProperties`, `Settings.Secure.android_id`, `WifiInfo`/`TelephonyManager`, `__system_property_get`/`read`, `getprop`, and `/proc/cpuinfo` & `/proc/version`.
- **Hardened Per-Package Targeting**: Ready-to-use device presets (Pixel 8 Pro, Galaxy S24 Ultra, ROG Phone 8, Xiaomi 14 Pro, Custom/Random), strict system/WebView exclusion guards, and `0600` root config storage under `/data/adb/reshift`.

---

### 🔒 Stealth, Zygisk, Unix Socket RPC & Security Hardening
Built for stability on modern Android versions including **Android 16+**:
- **Unix Abstract Socket RPC Bridge**: NDJSON-framed IPC over Linux abstract domain sockets (`@<socketName>`) with automatic TCP localhost fallback to avoid port conflicts and detection.
- **Zygisk & Frida Server Hardening**: Localhost-only `frida-server` binding (`127.0.0.1`), Android 16+ stability flags (`-P`, `-C`), `DLCLOSE_MODULE_LIBRARY` for non-target processes, per-package stealth tags, and automatic `/data/local/tmp` artifact scrubbing.
- **Strict Keystore Encryption**: Zero silent plaintext fallback for API keys and sensitive secrets (`EncryptionManager`).
- **Reactive Logs & Bounded Stalker Tracer**: Throttled `StateFlow` logcat/Frida streams with regex filtering, pause/resume snapshotting, tag isolation, and memory-bounded Stalker call-tree tracing.
- **Beginner Mode & Onboarding**: Guided onboarding wizard and contextual help tooltips for newcomers alongside full power-user controls.

---

## Getting Started

### Option A: Root / Zygisk Mode (Full Suite)
1. **Prerequisites**: A rooted Android device (Android 8.0+ / up to Android 16+) running **Magisk**, **KernelSU**, or **APatch**.
2. **Install the Zygisk Module**: Flash the bundled `ReShift.zip` directly from ReShift or via your root manager, then reboot.
3. **Configure Targets**: Enable Zygisk and select target apps/scripts in the ReShift UI.

### Option B: Non-Root Mode (APK Patcher)
1. Open **Frida Patcher** inside ReShift.
2. Select an installed app or local `.apk`, attach your Frida script/config, and build a re-signed patched APK.
3. Install and launch the patched APK — no root required.

### Optional: AI Reverse Engineering Setup
- Go to **Settings → LLM / AI** to download an On-Device GGUF model (Qwen 2.5 Coder 1.5B / 3B / 7B) or configure a **Gemini API key** / **Ollama** endpoint.

---

## 📋 Changelog

See the full version history and technical release notes in **[CHANGELOG.md](CHANGELOG.md)**.

---

## 🤝 Credits & Acknowledgements

Special thanks to the open-source security research community and project authors whose work powers ReShift:
- **[Frida-Toolkit](https://github.com/Ishanoshada/Frida-Toolkit)** by [@Ishanoshada](https://github.com/Ishanoshada) – For the comprehensive collection of 860+ Android, iOS, Windows, and cross-platform Frida instrumentation scripts integrated into ReShift's built-in module library (`FRIDA-TOOLKIT by Ishanoshada`).
- **[Frida](https://github.com/frida/frida)** by Ole André Vadla Ravnås – Dynamic instrumentation toolkit.
- **[Dobby](https://github.com/jmpews/Dobby)** by [@jmpews](https://github.com/jmpews) – Multi-platform lightweight inline hooking engine.
- **[Capstone Engine](https://github.com/capstone-engine/capstone)** & **[Keystone Engine](https://github.com/keystone-engine/keystone)** by Nguyen Anh Quynh – Disassembly and assembly frameworks.
- **[llama.cpp](https://github.com/ggerganov/llama.cpp)** by Georgi Gerganov – High-performance C++ LLM inference engine for on-device GGUF execution.
- **[ByteHook](https://github.com/bytedance/bhook)** by ByteDance – High-performance Android PLT/GOT hook library.

---

## 📜 License & Disclaimer

This tool is created for educational, security research, and authorized testing purposes only.

> [!CAUTION]
> Reverse engineering or modifying applications without authorization may violate their Terms of Service or local laws. Use this tool responsibly and ethically.
