/* Gilla Bot Spawner — v1 RECON.
 *
 * Injected into the running Gilla game with frida-inject (root).
 * This version does NOT spawn bots yet. It reads the live Photon state
 * out of the game process and logs it, so the real spawner (v2) can be
 * written against what the game actually exposes:
 *   - which Photon assemblies/classes exist (PUN 2 vs Realtime vs Fusion)
 *   - whether PhotonNetwork is connected, current room name, player count
 *   - the AppId the game connects with
 *
 * Config the app fills in per run (template placeholders):
 *   __BOT_COUNT__  how many bots to spawn (v2)
 *   __BOT_PREFIX__ bot name prefix (v2)
 *   __ROOM__       room code to join (v2; empty = the room already open)
 *
 * Log tag: [GILLA]. Read it with: adb logcat -s (frida-inject stdout)
 * or from /data/local/tmp/gilla-inject.log on the Quest.
 */

var TAG = '[GILLA]';
var BOT_COUNT = __BOT_COUNT__;
var BOT_PREFIX = '__BOT_PREFIX__';
var ROOM = '__ROOM__';

function log(s) {
    try { console.log(TAG + ' ' + s); } catch (e) {}
}

var fns = {};
var classCache = {};

function getExport(mod, name) {
    var e = Process.getModuleByName(mod).getExportByName(name);
    if (e.isNull()) throw new Error('export not found: ' + name);
    return e;
}

function resolveExports() {
    try {
        fns.domain_get = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_domain_get'), 'pointer', []);
        fns.thread_attach = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_thread_attach'), 'pointer', ['pointer']);
        fns.domain_get_assemblies = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_domain_get_assemblies'), 'pointer', ['pointer', 'pointer']);
        fns.assembly_get_image = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_assembly_get_image'), 'pointer', ['pointer']);
        fns.image_get_name = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_image_get_name'), 'pointer', ['pointer']);
        fns.class_from_name = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_class_from_name'), 'pointer', ['pointer', 'pointer', 'pointer']);
        fns.class_get_method_from_name = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_class_get_method_from_name'), 'pointer', ['pointer', 'pointer', 'int']);
        fns.runtime_invoke = new NativeFunction(
            getExport('libil2cpp.so', 'il2cpp_runtime_invoke'), 'pointer', ['pointer', 'pointer', 'pointer', 'pointer']);
        log('il2cpp exports resolved');
        return true;
    } catch (e) {
        log('ERROR resolving il2cpp exports: ' + e);
        return false;
    }
}

/* Il2CppString: [klass:8][monitor:8][length:int32 @0x10][chars UTF-16 @0x14] */
function readIl2CppString(p) {
    try {
        if (p.isNull()) return null;
        var len = p.add(0x10).readS32();
        if (len < 0 || len > 512) return null;
        return p.add(0x14).readUtf16String(len);
    } catch (e) { return null; }
}

function listImages() {
    var out = [];
    try {
        var domain = fns.domain_get();
        if (domain.isNull()) return out;
        var sizePtr = Memory.alloc(8);
        var assemblies = fns.domain_get_assemblies(domain, sizePtr);
        var n = sizePtr.readU64().valueOf();
        for (var i = 0; i < n; i++) {
            var asm = assemblies.add(i * 8).readPointer();
            var img = fns.assembly_get_image(asm);
            var name = fns.image_get_name(img).readUtf8String();
            if (name) out.push({ name: name, img: img });
        }
    } catch (e) { log('ERROR listImages: ' + e); }
    return out;
}

function findClassInImages(images, namespace, name) {
    for (var i = 0; i < images.length; i++) {
        try {
            var k = fns.class_from_name(
                images[i].img, Memory.allocUtf8String(namespace), Memory.allocUtf8String(name));
            if (!k.isNull()) return k;
        } catch (e) {}
    }
    return null;
}

function getMethod(klass, name, argc) {
    try {
        var m = fns.class_get_method_from_name(
            klass, Memory.allocUtf8String(name), argc);
        return m.isNull() ? null : m;
    } catch (e) { return null; }
}

/* Call a method via il2cpp_runtime_invoke. Returns the raw result
 * pointer (boxed value for value types, object pointer otherwise),
 * or null when the call threw / failed. */
function invoke(method, obj) {
    try {
        var excPtr = Memory.alloc(8);
        excPtr.writePointer(ptr(0));
        var ret = fns.runtime_invoke(method, obj || ptr(0), ptr(0), excPtr);
        var exc = excPtr.readPointer();
        if (!exc.isNull()) return null;
        return ret;
    } catch (e) { return null; }
}

function invokeBool(method, obj) {
    var ret = invoke(method, obj);
    if (ret === null || ret.isNull()) return null;
    return ret.add(0x10).readU8() !== 0; /* boxed bool value @ +0x10 */
}

function invokeInt(method, obj) {
    var ret = invoke(method, obj);
    if (ret === null || ret.isNull()) return null;
    return ret.add(0x10).readS32(); /* boxed int value @ +0x10 */
}

function invokeString(method, obj) {
    var ret = invoke(method, obj);
    if (ret === null || ret.isNull()) return null;
    return readIl2CppString(ret);
}

var photonNetwork = null;
var loadBalancingClient = null;
var roomClass = null;
var lastStateLine = '';

function reconOnce(images) {
    var photonImages = images.filter(function (im) {
        return im.name.indexOf('Photon') !== -1;
    });
    if (photonImages.length === 0) {
        log('RECON: no Photon assemblies loaded — this game may not use Photon, or it has not loaded the networking yet');
        return false;
    }
    log('RECON: Photon assemblies: ' + photonImages.map(function (im) { return im.name; }).join(', '));

    if (!photonNetwork) {
        photonNetwork = findClassInImages(photonImages, 'Photon.Pun', 'PhotonNetwork');
        if (!photonNetwork) photonNetwork = findClassInImages(images, 'Photon.Pun', 'PhotonNetwork');
        log('RECON: PhotonNetwork ' + (photonNetwork ? 'FOUND' : 'not found'));
    }
    if (!loadBalancingClient) {
        loadBalancingClient = findClassInImages(photonImages, 'Photon.Realtime', 'LoadBalancingClient');
        if (!loadBalancingClient) loadBalancingClient = findClassInImages(images, 'Photon.Realtime', 'LoadBalancingClient');
        log('RECON: LoadBalancingClient ' + (loadBalancingClient ? 'FOUND' : 'not found'));
    }
    if (!roomClass) {
        roomClass = findClassInImages(photonImages, 'Photon.Realtime', 'Room');
        if (!roomClass) roomClass = findClassInImages(images, 'Photon.Realtime', 'Room');
        log('RECON: Room ' + (roomClass ? 'FOUND' : 'not found'));
    }
    var photonView = findClassInImages(photonImages, 'Photon.Pun', 'PhotonView');
    log('RECON: PhotonView ' + (photonView ? 'FOUND (PUN 2 style)' : 'not found'));
    return true;
}

function stateLine() {
    if (!photonNetwork) return null;
    var mConnected = getMethod(photonNetwork, 'get_IsConnected', 0);
    if (!mConnected) return 'PhotonNetwork found but get_IsConnected not resolvable';
    var connected = invokeBool(mConnected, null);
    if (connected === null) return 'get_IsConnected call failed';
    if (!connected) return 'not connected to Photon (menu / offline?)';
    var mRoom = getMethod(photonNetwork, 'get_CurrentRoom', 0);
    if (!mRoom) return 'connected, but get_CurrentRoom not resolvable';
    var room = invoke(mRoom, null);
    if (room === null || room.isNull()) return 'connected, no current room';
    var name = null, count = null, max = null;
    if (roomClass) {
        var mName = getMethod(roomClass, 'get_Name', 0);
        if (mName) name = invokeString(mName, room);
        var mCount = getMethod(roomClass, 'get_PlayerCount', 0);
        if (mCount) count = invokeInt(mCount, room);
        var mMax = getMethod(roomClass, 'get_MaxPlayers', 0);
        if (mMax) max = invokeInt(mMax, room);
    }
    return 'connected, room=' + (name === null ? '?' : name) +
        ' players=' + (count === null ? '?' : count) + '/' + (max === null ? '?' : max);
}

function main() {
    log('Gilla Bot Spawner v1 (RECON) — bots=' + BOT_COUNT + ' prefix=' + BOT_PREFIX + ' room=' + (ROOM || '(current)'));
    if (!resolveExports()) return;
    try {
        var domain = fns.domain_get();
        if (!domain.isNull()) fns.thread_attach(domain);
    } catch (e) {}
    var images = listImages();
    log('assemblies loaded: ' + images.length);
    if (!reconOnce(images)) return;
    log('RECON done — watching Photon state every 5s. Play a match / join a room and the state line updates here.');
    setInterval(function () {
        try {
            var line = stateLine();
            if (line !== null && line !== lastStateLine) {
                lastStateLine = line;
                log('STATE: ' + line);
            }
        } catch (e) {}
    }, 5000);
}

setTimeout(main, 3000);
