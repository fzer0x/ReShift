/**
 * @name ReShift JNI RegisterNatives Auto-Mapper & Runtime DEX Unpacker
 * @description Intercepts ART RegisterNatives calls to map stripped JNI methods to exact .so + RVA
 * offsets, and unpacks dynamically loaded / decrypted DEX files from InMemoryDexClassLoader,
 * ART DexFileLoader::OpenCommon, and anonymous memory sweeps.
 * @author ReShift Security Research
 * @arch arm64, arm, x86, x86_64
 * @category decompiler
 * @tags jni, registernatives, dex, unpacker, art, decompiler
 */

'use strict';

(function () {
    const TAG = "[ReShift-Unpacker]";
    const dumpedDexKeys = new Set();
    const seenJniKeys = new Set();
    let dexDumpCounter = 0;

    function resolvePackageName() {
        try {
            if (typeof TARGET_PACKAGE !== 'undefined' && TARGET_PACKAGE) return TARGET_PACKAGE;
        } catch (_) {}
        try {
            const f = new File("/proc/self/cmdline", "r");
            const line = f.readLine();
            f.close();
            if (line) return line.split('\x00')[0].trim();
        } catch (_) {}
        return "unknown.package";
    }

    const PKG = resolvePackageName();
    const DUMP_DIR = `/data/data/${PKG}/cache/reshift_unpacked`;

    function emitJson(obj) {
        obj.packageName = obj.packageName || PKG;
        obj.timestamp = Date.now();
        try {
            console.log(JSON.stringify(obj));
        } catch (e) {
            console.log(`${TAG} emitJson error: ${e.message}`);
        }
    }

    // Ensure dump directory exists using native mkdir()
    const mkdirPtr = Module.findExportByName("libc.so", "mkdir");
    const nativeMkdir = mkdirPtr ? new NativeFunction(mkdirPtr, "int", ["pointer", "int"]) : null;

    function ensureDumpDir() {
        if (!nativeMkdir) return;
        try {
            nativeMkdir(Memory.allocUtf8String(`/data/data/${PKG}/cache`), 0o771);
            nativeMkdir(Memory.allocUtf8String(DUMP_DIR), 0o771);
        } catch (_) {}
    }

    function readU32Safe(addr) {
        try {
            return addr.readU32();
        } catch (_) {
            return 0;
        }
    }

    function fnv1a32(bytes) {
        let hash = 2166136261 >>> 0;
        const limit = Math.min(bytes.length, 4096);
        for (let i = 0; i < limit; i++) {
            hash ^= bytes[i];
            hash = Math.imul(hash, 16777619) >>> 0;
        }
        return hash.toString(16).padStart(8, "0");
    }

    /**
     * Validates a standard DEX ("dex\n03x\0") or CDEX ("cdex001\0") header in memory and writes it to disk.
     */
    function tryDumpDexFromMemory(basePtr, hintSize, sourceLabel) {
        if (!basePtr || basePtr.isNull()) return false;
        try {
            const magicBytes = new Uint8Array(basePtr.readByteArray(8));
            const isDex = magicBytes[0] === 0x64 && magicBytes[1] === 0x65 &&
                          magicBytes[2] === 0x78 && magicBytes[3] === 0x0a &&
                          magicBytes[7] === 0x00;
            const isCdex = magicBytes[0] === 0x63 && magicBytes[1] === 0x64 &&
                           magicBytes[2] === 0x65 && magicBytes[3] === 0x78;
            if (!isDex && !isCdex) return false;

            const fileSize = readU32Safe(basePtr.add(0x20));
            const headerSize = readU32Safe(basePtr.add(0x24));
            const endianTag = readU32Safe(basePtr.add(0x28));
            const classDefsSize = readU32Safe(basePtr.add(0x60));

            const effectiveSize = (fileSize >= 0x70 && fileSize <= 100 * 1024 * 1024)
                ? fileSize
                : (hintSize && hintSize >= 0x70 && hintSize <= 100 * 1024 * 1024 ? hintSize : 0);

            if (effectiveSize < 0x70) return false;
            if (isDex && headerSize !== 0x70) return false;
            if (isDex && endianTag !== 0x12345678 && endianTag !== 0x78563412) return false;

            const sample = new Uint8Array(basePtr.readByteArray(Math.min(effectiveSize, 4096)));
            const hash = fnv1a32(sample);
            const dedupKey = `${effectiveSize}_${hash}_${classDefsSize}`;
            if (dumpedDexKeys.has(dedupKey)) return false;
            dumpedDexKeys.add(dedupKey);

            ensureDumpDir();
            dexDumpCounter++;
            const ext = isCdex ? "cdex" : "dex";
            const fileName = `unpacked_${dexDumpCounter}_${effectiveSize}_${hash}.${ext}`;
            const fullPath = `${DUMP_DIR}/${fileName}`;

            const raw = basePtr.readByteArray(effectiveSize);
            const outFile = new File(fullPath, "wb");
            outFile.write(raw);
            outFile.flush();
            outFile.close();

            const magicStr = String.fromCharCode(
                magicBytes[0], magicBytes[1], magicBytes[2],
                magicBytes[3] === 0x0a ? 0x20 : magicBytes[3],
                magicBytes[4], magicBytes[5], magicBytes[6]
            ).trim();

            console.log(`${TAG} [DEX] Unpacked ${fileName} (${effectiveSize} bytes, ${classDefsSize} classes) via ${sourceLabel}`);
            emitJson({
                type: "dex_unpacked",
                fileName: fileName,
                filePath: fullPath,
                sizeBytes: effectiveSize,
                magic: magicStr,
                source: sourceLabel,
                classCount: classDefsSize,
                baseAddress: basePtr.toString()
            });
            return true;
        } catch (_) {
            return false;
        }
    }

    // =========================================================================
    // 1. JNI RegisterNatives Auto-Mapper
    // =========================================================================

    function resolveJavaClassName(envPtr, jclazz) {
        try {
            if (typeof Java !== 'undefined' && Java.available) {
                const env = Java.vm.tryGetEnv();
                if (env) {
                    return env.getClassName(jclazz);
                }
            }
        } catch (_) {}
        return `jclass@${jclazz}`;
    }

    function hookRegisterNatives() {
        const libart = Process.findModuleByName("libart.so");
        if (!libart) {
            console.log(`${TAG} libart.so not found; skipping native RegisterNatives hook.`);
            return;
        }

        const symbols = libart.enumerateSymbols();
        const targets = symbols.filter(s =>
            s.name.indexOf("RegisterNatives") !== -1 &&
            s.name.indexOf("CheckJNI") === -1 &&
            s.name.indexOf("art3JNI") !== -1
        );

        let hooked = 0;
        for (const sym of targets) {
            try {
                Interceptor.attach(sym.address, {
                    onEnter(args) {
                        try {
                            const env = args[0];
                            const jclazz = args[1];
                            const methodsPtr = args[2];
                            const methodCount = args[3].toInt32();
                            if (!methodsPtr || methodsPtr.isNull() || methodCount <= 0 || methodCount > 4096) {
                                return;
                            }

                            const className = resolveJavaClassName(env, jclazz);
                            const ptrSize = Process.pointerSize;
                            const structSize = ptrSize * 3; // { const char* name; const char* signature; void* fnPtr; }

                            for (let i = 0; i < methodCount; i++) {
                                const entry = methodsPtr.add(i * structSize);
                                const namePtr = entry.readPointer();
                                const sigPtr = entry.add(ptrSize).readPointer();
                                const fnPtr = entry.add(ptrSize * 2).readPointer();

                                const methodName = (!namePtr.isNull() ? namePtr.readCString() : "") || `native_${i}`;
                                const signature = (!sigPtr.isNull() ? sigPtr.readCString() : "") || "()V";

                                const mod = Process.findModuleByAddress(fnPtr);
                                const moduleName = mod ? mod.name : "anonymous";
                                const rvaHex = mod ? ("0x" + fnPtr.sub(mod.base).toString(16)) : fnPtr.toString();

                                let symbolName = "";
                                try {
                                    const ds = DebugSymbol.fromAddress(fnPtr);
                                    if (ds && ds.name) symbolName = ds.name;
                                } catch (_) {}

                                const key = `${className}#${methodName}${signature}@${moduleName}+${rvaHex}`;
                                if (seenJniKeys.has(key)) continue;
                                seenJniKeys.add(key);

                                console.log(`${TAG} [JNI] ${className}.${methodName}${signature} -> ${moduleName} + ${rvaHex} (${fnPtr})`);
                                emitJson({
                                    type: "jni_register_native",
                                    className: className,
                                    methodName: methodName,
                                    signature: signature,
                                    moduleName: moduleName,
                                    rvaHex: rvaHex,
                                    fnPtrHex: fnPtr.toString(),
                                    symbolName: symbolName
                                });
                            }
                        } catch (innerErr) {
                            console.log(`${TAG} RegisterNatives parse error: ${innerErr.message}`);
                        }
                    }
                });
                hooked++;
            } catch (_) {}
        }

        console.log(`${TAG} Hooked ${hooked} ART RegisterNatives symbol(s) in libart.so`);
    }

    // =========================================================================
    // 2. Native ART DexFileLoader::OpenCommon Unpacker
    // =========================================================================

    function hookArtDexLoader() {
        const candidateLibs = ["libdexfile.so", "libart.so"];
        let hooked = 0;

        for (const libName of candidateLibs) {
            const mod = Process.findModuleByName(libName);
            if (!mod) continue;

            const syms = mod.enumerateSymbols().filter(s =>
                s.name.indexOf("OpenCommon") !== -1 &&
                s.name.indexOf("DexFileLoader") !== -1
            );

            for (const sym of syms) {
                try {
                    Interceptor.attach(sym.address, {
                        onEnter(args) {
                            // Try both (this, base, size, ...) and static (base, size, ...) ABI layouts
                            for (let idx = 0; idx <= 3; idx++) {
                                try {
                                    const candidate = args[idx];
                                    if (!candidate || candidate.isNull()) continue;
                                    if (tryDumpDexFromMemory(candidate, 0, `${libName}::OpenCommon`)) {
                                        break;
                                    }
                                    // Android 14+ DexFileContainer*: check first 3 pointer fields for begin()
                                    for (let fieldOff = 0; fieldOff <= Process.pointerSize * 2; fieldOff += Process.pointerSize) {
                                        const innerPtr = candidate.add(fieldOff).readPointer();
                                        if (tryDumpDexFromMemory(innerPtr, 0, `${libName}::OpenCommon(Container)`)) {
                                            return;
                                        }
                                    }
                                } catch (_) {}
                            }
                        }
                    });
                    hooked++;
                } catch (_) {}
            }
        }

        console.log(`${TAG} Hooked ${hooked} ART DexFileLoader::OpenCommon symbol(s)`);
    }

    // =========================================================================
    // 3. Java InMemoryDexClassLoader & DexClassLoader Unpacker
    // =========================================================================

    function dumpByteBufferDex(byteBuffer, sourceLabel) {
        try {
            if (!byteBuffer) return;
            const dup = byteBuffer.duplicate();
            dup.rewind();
            const remaining = dup.remaining();
            if (remaining < 0x70 || remaining > 100 * 1024 * 1024) return;

            const jBytes = Java.array('byte', new Array(remaining).fill(0));
            dup.get(jBytes);

            const nativeBuf = Memory.alloc(remaining);
            const u8 = new Uint8Array(remaining);
            for (let i = 0; i < remaining; i++) {
                u8[i] = jBytes[i] & 0xFF;
            }
            nativeBuf.writeByteArray(u8.buffer);
            tryDumpDexFromMemory(nativeBuf, remaining, sourceLabel);
        } catch (e) {
            console.log(`${TAG} ByteBuffer dump error: ${e.message}`);
        }
    }

    function hookJavaDexClassLoaders() {
        if (typeof Java === 'undefined' || !Java.available) return;
        Java.perform(function () {
            try {
                const InMemoryDexCL = Java.use("dalvik.system.InMemoryDexClassLoader");
                InMemoryDexCL.$init.overloads.forEach(function (overload) {
                    overload.implementation = function () {
                        try {
                            const first = arguments[0];
                            if (first) {
                                if (first.$className && first.$className.indexOf("ByteBuffer") !== -1) {
                                    dumpByteBufferDex(first, "InMemoryDexClassLoader");
                                } else if (first.length !== undefined) {
                                    for (let i = 0; i < first.length; i++) {
                                        dumpByteBufferDex(first[i], "InMemoryDexClassLoader[]");
                                    }
                                }
                            }
                        } catch (_) {}
                        return overload.apply(this, arguments);
                    };
                });
                console.log(`${TAG} Hooked dalvik.system.InMemoryDexClassLoader`);
            } catch (e) {
                console.log(`${TAG} InMemoryDexClassLoader hook skipped: ${e.message}`);
            }

            try {
                const DexCL = Java.use("dalvik.system.DexClassLoader");
                DexCL.$init.overloads.forEach(function (overload) {
                    overload.implementation = function () {
                        try {
                            const dexPath = arguments[0];
                            if (dexPath) {
                                console.log(`${TAG} [DEX] DexClassLoader loading: ${dexPath}`);
                            }
                        } catch (_) {}
                        return overload.apply(this, arguments);
                    };
                });
            } catch (_) {}
        });
    }

    // =========================================================================
    // 4. Active In-Memory DEX Magic Sweep (catches already-unpacked DEXs)
    // =========================================================================

    function sweepMemoryForDex() {
        let found = 0;
        const ranges = Process.enumerateRanges({ protection: 'r--', coalesce: false });
        for (const r of ranges) {
            if (r.size < 0x1000 || r.size > 128 * 1024 * 1024) continue;
            const path = (r.file && r.file.path) ? r.file.path : "";
            // Skip system framework oat/art/boot images to keep focus on app/packed DEXs
            if (path.startsWith("/system/") || path.startsWith("/apex/") || path.startsWith("/vendor/")) {
                continue;
            }
            try {
                // Fast check at page start first
                if (tryDumpDexFromMemory(r.base, r.size, path ? `MemSweep(${path.split('/').pop()})` : "MemSweep(anon)")) {
                    found++;
                    continue;
                }
                // Pattern scan for "dex\n03" (64 65 78 0A 30 33) inside anonymous/app rw/r regions
                if (!path || path.indexOf(PKG) !== -1) {
                    const matches = Memory.scanSync(r.base, Math.min(r.size, 16 * 1024 * 1024), "64 65 78 0A 30 33");
                    for (const m of matches) {
                        if (tryDumpDexFromMemory(m.address, r.size, "MemSweep(scan)")) {
                            found++;
                        }
                    }
                }
            } catch (_) {}
        }
        console.log(`${TAG} Memory DEX sweep completed (${found} new DEX file(s) dumped)`);
    }

    // Initialize hooks immediately (early spawn safe)
    hookRegisterNatives();
    hookArtDexLoader();
    hookJavaDexClassLoaders();

    // Perform a delayed sweep after app startup/unpacker decryption finishes
    setTimeout(sweepMemoryForDex, 3500);
    setTimeout(sweepMemoryForDex, 9000);

    console.log(`${TAG} JNI RegisterNatives Auto-Mapper & Runtime DEX Unpacker active for ${PKG}`);
})();
