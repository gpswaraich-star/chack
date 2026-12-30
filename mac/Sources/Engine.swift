import Foundation

/// One clip as stored and exchanged. Each field pair merges by "latest time wins", so devices that were apart
/// end up with the same history whatever order they talk in. Same rules as android/src/.../Engine.java.
struct Record: Codable, Equatable {
    var c: String?       // encrypted payload; nil once deleted
    var t: Double = 0    // when it was last copied
    var p = false        // pinned
    var pt: Double = 0   // when that was last changed
    var d: Double = 0    // when it was last deleted
    var alive: Bool { c != nil && t > d }
    var pinned: Bool { p && pt > d }
    var stamp: Double { max(t, pt, d) }

    mutating func merge(_ o: Record) {
        if o.t > t { t = o.t; c = o.c }
        if o.pt > pt { pt = o.pt; p = o.p }
        d = max(d, o.d)
        if t <= d { c = nil }
    }
}

@MainActor
final class Engine: ObservableObject {
    static let keepFor: Double = 30 * 86_400_000  // unpinned clips, and the memory of deleted ones
    static var keepRecent = 2000, keepImages = 200  // only a safety net for disk space
    var clock: () -> Double = { (Date().timeIntervalSince1970 * 1000).rounded() }  // replaced in tests
    private var hourly: Timer?

    @Published private(set) var linked = false
    @Published private(set) var clips: [Clip] = []  // newest first
    @Published private(set) var email = ""
    @Published private(set) var phones: [Lan.Route] = []  // connected right now
    @Published private(set) var bluetoothProblem: String?
    /// Called when another device copied something new.
    var onRemoteCopy: ((Clip) -> Void)?
    /// Persist (or erase, on nil) the session. False if that failed.
    var onSession: ((Session?) -> Bool)?

    let deviceID: String, deviceName: String
    private let folder: URL, port: UInt16
    private var keys: Keys?
    private var lan: Lan?
    private let useBluetooth: Bool
    private var bluetooth: Bluetooth?
    private var records: [String: Record] = [:]
    private var plain: [String: (c: String, p: Payload)] = [:]
    private var lastCopy: Double = 0  // time of the newest copy the clipboard has already had its chance at

    init(deviceID: String, deviceName: String, folder: URL, port: UInt16 = Lan.defaultPort, bluetooth: Bool = false) {
        useBluetooth = bluetooth
        self.deviceID = deviceID; self.deviceName = deviceName; self.folder = folder; self.port = port
    }

    /// Named after the password's tag, so a password change switches over in one step: when the new session is saved.
    private func historyFile(_ k: Keys) -> URL {
        folder.appendingPathComponent("history-\(Lan.tag(k).map { String(format: "%02x", $0) }.joined()).json")
    }
    private var imageFolder: URL { folder.appendingPathComponent("images") }
    private func imageFile(_ id: String) -> URL { imageFolder.appendingPathComponent(id) }

    func link(email: String, password: String) async {
        let email = Keys.normalize(email: email)
        let s = Session(email: email, keys: await Task.detached { Keys(email: email, password: password) }.value)
        _ = onSession?(s)
        resume(s)
    }

    /// Re-encrypts everything here with a new password. Other devices need the new password before they connect again.
    func changePassword(_ password: String) async -> Bool {
        let mail = email
        let new = Session(email: mail, keys: await Task.detached { Keys(email: mail, password: password) }.value)
        guard let old = keys, new.keys != old else { return keys != nil }
        var moved: [String: Record] = [:]
        do {
            for clip in clips {  // deleted clips are left behind: their new ids can't be known
                guard var r = records[clip.id], let p = plain[clip.id]?.p else { continue }
                var id = Vault.clipID(p.x, new.keys)
                if p.m != nil {
                    guard let data = image(clip.id) else { continue }
                    id = Vault.imageID(data, new.keys)
                    try Vault.sealBlob(data, id: id, new.keys).write(to: imageFile(id), options: .atomic)
                }
                r.c = try Vault.seal(p, id: id, new.keys)
                moved[id] = r
            }
            try JSONEncoder().encode(moved).write(to: historyFile(new.keys), options: .atomic)
        } catch { NSLog("Chack: password not changed: \(error.localizedDescription)"); return false }
        guard onSession?(new) != false else { return false }
        disconnect()
        try? FileManager.default.removeItem(at: historyFile(old))
        resume(new)
        changed()  // also removes the pictures stored under the old password
        return true
    }

    private func disconnect() {
        hourly?.invalidate()
        lan?.stop(); lan = nil
        bluetooth?.stop(); bluetooth = nil; bluetoothProblem = nil
        records = [:]; plain = [:]; clips = []; phones = []; lastCopy = 0
    }

    func resume(_ s: Session) {
        keys = s.keys
        email = s.email
        try? FileManager.default.createDirectory(at: imageFolder, withIntermediateDirectories: true)
        if let d = try? Data(contentsOf: historyFile(s.keys)), let r = try? JSONDecoder().decode([String: Record].self, from: d) { records = r }
        rebuild()
        lastCopy = clips.first?.time ?? 0
        changed()  // clears out what expired while the app was closed
        hourly = Timer.scheduledTimer(withTimeInterval: 3600, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.changed() } }
        let lan = Lan(keys: s.keys, deviceID: deviceID, port: port)
        lan.index = { [weak self] in (self?.records ?? [:]).mapValues { [$0.t, $0.pt, $0.d] } }
        lan.newer = { [weak self] in self?.newer(than: $0) ?? [] }
        lan.message = { [weak self] in self?.message($0, old: true, image: $1) }
        lan.onRecord = { [weak self] in self?.received($0) ?? false }
        lan.onSynced = { [weak self] in self?.offerNewest() }
        lan.onPeers = { [weak self, weak lan] in self?.phones = lan?.routes ?? [] }
        self.lan = lan
        lan.start()
        if useBluetooth {
            let b = Bluetooth(tag: Lan.tag(s.keys))
            b.onLink = { [weak self] in self?.accept($0) }
            b.onProblem = { [weak self] in self?.bluetoothProblem = $0 }
            bluetooth = b
            b.start()
        }
        linked = true
    }

    func accept(_ link: Link) { lan?.accept(link) }

    /// Also erases this device's history. Other devices keep theirs.
    func unlink() {
        if let keys { try? FileManager.default.removeItem(at: historyFile(keys)) }
        disconnect()
        keys = nil; email = ""
        try? FileManager.default.removeItem(at: imageFolder)
        _ = onSession?(nil)
        linked = false
    }

    func wake() { lan?.start() }

    // MARK: Changes made here

    /// Never behind anything seen so far, so a slow clock can't make a new copy look old.
    private func now() -> Double {
        max(clock(), (records.values.map(\.stamp).max() ?? 0) + 1)
    }

    @discardableResult
    func add(_ text: String) -> Bool {
        guard let keys, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              text.utf8.count <= Vault.maxBytes else { return false }
        return add(Payload(x: text, n: deviceName, i: deviceID), id: Vault.clipID(text, keys))
    }

    @discardableResult
    func add(_ p: Picture) -> Bool {
        guard let keys, p.data.count <= Vault.maxImage else { return false }
        let id = Vault.imageID(p.data, keys)
        guard store(p.data, id) else { return false }
        return add(Payload(x: p.label, n: deviceName, i: deviceID, m: p.mime, h: p.thumb), id: id)
    }

    private func add(_ payload: Payload, id: String) -> Bool {
        guard let keys, let c = try? Vault.seal(payload, id: id, keys) else { return false }
        let t = now()
        records[id, default: Record()].merge(Record(c: c, t: t))
        lastCopy = t
        changed()
        send(id)
        return true
    }

    func setPinned(_ clip: Clip, _ on: Bool) {
        let t = now()
        records[clip.id]?.merge(Record(p: on, pt: t))
        send(clip.id)
        changed()
    }

    func delete(_ clip: Clip) { delete([clip]) }
    func clearRecent() { delete(clips.filter { !$0.pinned }) }

    private func delete(_ gone: [Clip]) {
        let t = now()
        for c in gone { records[c.id]?.merge(Record(d: t)) }
        changed()
        for c in gone { send(c.id) }
    }

    // MARK: Exchange

    private func send(_ id: String) { if lan?.routes.isEmpty == false, let m = message(id, old: false, image: true) { lan?.send(m) } }

    private func message(_ id: String, old: Bool, image: Bool) -> [String: Any]? {
        guard let r = records[id] else { return nil }
        var m: [String: Any] = ["k": "rec", "id": id, "t": r.t, "p": r.p, "pt": r.pt, "d": r.d]
        if let c = r.c {
            m["c"] = c
            if image, plain[id]?.p.m != nil { m["b"] = self.image(id)?.base64EncodedString() }
        }
        if old { m["old"] = true }
        return m
    }

    /// Records the other device lacks, oldest first, and whether it needs the image too.
    private func newer(than theirs: [String: [Double]]) -> [(String, Bool)] {
        records.filter { id, r in
            guard let o = theirs[id], o.count == 3 else { return true }
            return r.t > o[0] || r.pt > o[1] || r.d > o[2]
        }.sorted { $0.value.t < $1.value.t }.map { id, _ in
            let o = theirs[id] ?? [0, 0, 0]
            return (id, o.count != 3 || o[0] <= o[2])  // it has no live copy
        }
    }

    /// True when it changed something here, so it should be passed on to other phones.
    private func received(_ m: [String: Any]) -> Bool {
        guard let keys, let id = m["id"] as? String, id.count == 40, id.allSatisfy(\.isHexDigit),
              let t = m["t"] as? Double, let p = m["p"] as? Bool, let pt = m["pt"] as? Double, let d = m["d"] as? Double else { return false }
        let new = Record(c: m["c"] as? String, t: t, p: p, pt: pt, d: d)
        if let c = new.c {
            guard let payload = Vault.open(c, id: id, keys) else { return false }
            if payload.m != nil, t > max(d, records[id]?.d ?? 0), !FileManager.default.fileExists(atPath: imageFile(id).path) {
                guard let b = (m["b"] as? String).flatMap({ Data(base64Encoded: $0) }), store(b, id) else { return false }
            }
        }
        let before = records[id]
        records[id, default: Record()].merge(new)
        guard records[id] != before else { return false }
        changed()
        if m["old"] == nil { offerNewest() }
        return true
    }

    private func offerNewest() {
        guard let n = clips.first, n.time > lastCopy else { return }
        lastCopy = n.time
        if n.deviceID != deviceID { onRemoteCopy?(n) }
    }

    // MARK: Storage. Everything on disk is encrypted; the key is in the Keychain.

    private func store(_ image: Data, _ id: String) -> Bool {
        guard let keys, let box = try? Vault.sealBlob(image, id: id, keys) else { return false }
        do { try box.write(to: imageFile(id), options: .atomic); return true }
        catch { NSLog("Chack: image not saved: \(error.localizedDescription)"); return false }
    }

    func image(_ id: String) -> Data? {
        guard let keys, let box = try? Data(contentsOf: imageFile(id)) else { return nil }
        return Vault.openBlob(box, id: id, keys)
    }

    private func changed() {
        guard let keys else { return }
        rebuild()
        // Every device trims by the same rule, so they agree without telling each other.
        var recent = 0, pictures = 0, drop: [String] = []
        let old = clock() - Engine.keepFor
        for c in clips where !c.pinned {
            // Counted from the last copy or unpinning, so an old clip doesn't vanish the moment it's unpinned.
            if let r = records[c.id], max(r.t, r.pt) <= old { drop.append(c.id) } else if recent < Engine.keepRecent, !c.isImage || pictures < Engine.keepImages { recent += 1; if c.isImage { pictures += 1 } }
            else { drop.append(c.id) }
        }
        for id in drop { records[id] = nil }
        records = records.filter { $0.value.alive || $0.value.stamp > old }
        if !drop.isEmpty { rebuild() }
        do { try JSONEncoder().encode(records).write(to: historyFile(keys), options: .atomic) }
        catch { NSLog("Chack: history not saved: \(error.localizedDescription)") }
        for f in (try? FileManager.default.contentsOfDirectory(atPath: imageFolder.path)) ?? [] where records[f]?.alive != true {
            try? FileManager.default.removeItem(at: imageFile(f))
        }
    }

    private func rebuild() {
        guard let keys else { return }
        var out: [Clip] = []
        for (id, r) in records where r.alive {
            if plain[id]?.c != r.c {
                guard let p = Vault.open(r.c!, id: id, keys) else { continue }
                plain[id] = (r.c!, p)
            }
            let p = plain[id]!.p
            out.append(Clip(id: id, text: p.x, device: p.n, deviceID: p.i, time: r.t, pinned: r.pinned,
                            mime: p.m, thumb: p.h.flatMap { Data(base64Encoded: $0) }))
        }
        plain = plain.filter { records[$0.key]?.alive == true }
        clips = out.sorted { $0.time > $1.time }
    }
}
