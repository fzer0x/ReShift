/**
 * @name Stalker Visualizer
 * @description Real-time Code Flow Tracing & Hot Path Analysis
 * @version 1.1
 * @author fzer0x
 */

'use strict';

const AGGREGATION_INTERVAL = 1000;
const MAX_EVENTS_PER_FLUSH = 100;
const MAX_TRACKED_DEPTH = 24;

let hitMap = {};
let symbolCache = {};
let stalkerActive = false;
let targetModule = null;
let pendingEvents = [];
let currentDepth = 0;
let flushTimer = null;
let tracedThreadId = null;

function resolveSymbol(address) {
    const addrStr = address.toString();
    if (symbolCache[addrStr]) return symbolCache[addrStr];

    try {
        const symbol = DebugSymbol.fromAddress(address);
        if (symbol && symbol.name) {
            symbolCache[addrStr] = symbol.name;
            return symbol.name;
        }
    } catch (e) {}

    const module = Process.findModuleByAddress(address);
    if (module) {
        const name = `${module.name}!0x${address.sub(module.base).toString(16)}`;
        symbolCache[addrStr] = name;
        return name;
    }

    return addrStr;
}

function flushHits() {
    if (Object.keys(hitMap).length > 0 || pendingEvents.length > 0) {
        const msg = {
            type: 'stalker_hits',
            hits: hitMap,
            tree: pendingEvents
        };
        send(msg);
        console.log(JSON.stringify(msg));
        hitMap = {};
        pendingEvents = [];
    }
}

global.startStalker = function(moduleName) {
    if (stalkerActive) return;
    targetModule = moduleName ? Process.findModuleByName(moduleName) : null;
    hitMap = {};
    pendingEvents = [];
    currentDepth = 0;
    tracedThreadId = Process.getCurrentThreadId();

    console.log(`[Stalker] Starting trace on thread ${tracedThreadId}`);

    Stalker.follow(tracedThreadId, {
        events: {
            call: true,
            ret: true,
            exec: false
        },
        onReceive: function(events) {
            const parsed = Stalker.parse(events, {
                annotate: true,
                stringify: false
            });

            parsed.forEach(ev => {
                const type = ev[0];
                if (type === 'call') {
                    const target = ev[2];
                    if (!targetModule || (target.compare(targetModule.base) >= 0 && target.compare(targetModule.base.add(targetModule.size)) < 0)) {
                        const addrStr = target.toString();
                        hitMap[addrStr] = (hitMap[addrStr] || 0) + 1;
                        const name = resolveSymbol(target);
                        if (pendingEvents.length < MAX_EVENTS_PER_FLUSH) {
                            pendingEvents.push({
                                type: 'enter',
                                name: name,
                                addr: addrStr,
                                depth: currentDepth
                            });
                        }
                        if (currentDepth < MAX_TRACKED_DEPTH) {
                            currentDepth++;
                        }
                    }
                } else if (type === 'ret') {
                    if (currentDepth > 0) {
                        currentDepth--;
                        if (pendingEvents.length < MAX_EVENTS_PER_FLUSH) {
                            pendingEvents.push({
                                type: 'exit',
                                depth: currentDepth
                            });
                        }
                    }
                }
            });
        }
    });

    stalkerActive = true;
    if (flushTimer !== null) {
        clearInterval(flushTimer);
    }
    flushTimer = setInterval(flushHits, AGGREGATION_INTERVAL);
};

global.stopStalker = function() {
    if (flushTimer !== null) {
        clearInterval(flushTimer);
        flushTimer = null;
    }
    if (stalkerActive && tracedThreadId !== null) {
        Stalker.unfollow(tracedThreadId);
    }
    stalkerActive = false;
    tracedThreadId = null;
    currentDepth = 0;
    flushHits();
    console.log('[Stalker] Stopped');
};

console.log('=== STALKER VISUALIZER SCRIPT LOADED ===');
