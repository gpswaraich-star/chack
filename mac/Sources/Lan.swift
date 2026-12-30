import CryptoKit
import Foundation
import Network

// Direct links between devices; nothing in between stores anything. The Mac listens on the local network (announced with
// Bonjour) and over Bluetooth, and phones connect. Same format as android/src/.../Lan.java.
//
// Phone: "CHK1" + 16 random bytes. Mac: 16 random bytes. Then frames both ways: 4-byte length + AES-GCM box.
// Each connection and direction has its own key, and frames are numbered, so nothing can be read, forged or replayed
// without the password. A frame's first byte says what follows: 0 a whole message, 1 part of a big one, 2 its last part.
// Whole messages go ahead of waiting parts, so text isn't held up by a picture on a slow link.
//
// After "hello", each side sends an "index" of what it has, then the "rec"ords the other lacks, then "synced".

private func lanKey(_ k: Keys, _ parts: Data...) -> SymmetricKey {
    let root = HMAC<SHA256>.authenticationCode(for: Data("lan".utf8), using: SymmetricKey(data: k.enc))
    return SymmetricKey(data: HMAC<SHA256>.authenticationCode(for: parts.reduce(Data(), +), using: SymmetricKey(data: Data(root))))
}

@MainActor
final class Lan {
    enum Route: Equatable { case wifi, bluetooth }
    nonisolated static let defaultPort: UInt16 = 47821
    static let maxFrame = 1_000_000, maxMessage = 9_000_000
    let keys: Keys, deviceID: String
    var index: () -> [String: [Double]] = { [:] }
    var newer: ([String: [Double]]) -> [(String, Bool)] = { _ in [] }
    var message: (_ id: String, _ image: Bool) -> [String: Any]? = { _, _ in nil }
    var onRecord: ([String: Any]) -> Bool = { _ in false }
    var onSynced: (() -> Void)?
    var onPeers: (() -> Void)?
    private let port: UInt16
    private var anyPort = false
    private var listener: NWListener?
    private var peers: [Peer] = []
    private var timer: Timer?
    private var stopped = false

    init(keys: Keys, deviceID: String, port: UInt16) { self.keys = keys; self.deviceID = deviceID; self.port = port }

    /// Lets a phone recognise the Mac with the same email and password without revealing them.
    static func tag(_ k: Keys) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: Data("lan-tag".utf8), using: SymmetricKey(data: k.id)).prefix(8))
    }

    var routes: [Route] { peers.filter(\.trusted).map(\.route) }

    func start() {
        listener?.cancel()
        peers.forEach { $0.close() }
        peers = []
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let params = NWParameters(tls: nil, tcp: tcp)
        params.allowLocalEndpointReuse = true
        guard let l = try? NWListener(using: params, on: anyPort ? .any : NWEndpoint.Port(rawValue: port)!) else { retry(); return }
        let tag = Lan.tag(keys).map { String(format: "%02x", $0) }.joined()
        l.service = .init(name: "chack-\(tag)-\(deviceID.prefix(8))", type: "_chack._tcp")
        l.newConnectionHandler = { [weak self] c in MainActor.assumeIsolated { self?.accept(TCPLink(c)) } }
        l.stateUpdateHandler = { [weak self, weak l] s in
            MainActor.assumeIsolated {
                if case .failed = s, let self, self.listener === l {
                    self.anyPort.toggle()  // the usual port may be taken
                    self.retry()
                }
            }
        }
        l.start(queue: .main)
        listener = l
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.sweep() }
        }
    }

    func stop() {
        stopped = true
        listener?.cancel(); listener = nil
        timer?.invalidate()
        peers.forEach { $0.close() }
        peers = []
    }

    private func retry() {
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in
            MainActor.assumeIsolated { if let self, !self.stopped { self.start() } }
        }
    }

    func accept(_ link: Link) {
        guard !stopped, peers.count < 16 else { link.close(); return }
        let p = Peer(link, keys)
        p.onMessage = { [weak self, weak p] m in if let p { self?.handle(m, from: p) } }
        p.onClose = { [weak self, weak p] in
            guard let self, let p else { return }
            self.peers.removeAll { $0 === p }
            self.onPeers?()
        }
        peers.append(p)
        link.start()
    }

    /// Phones ping every 20 s. Strangers get 15 s to prove they know the password.
    private func sweep() {
        for p in peers where Date().timeIntervalSince(p.heard) > (p.trusted ? 60 : 15) { p.close() }
    }

    private func handle(_ m: [String: Any], from p: Peer) {
        let kind = m["k"] as? String
        if kind == "hello" {
            peers.filter { $0 !== p && $0.name == m["i"] as? String }.forEach { $0.close() }  // its old connection
            p.name = m["i"] as? String
            p.trusted = true
            let port = Int(listener?.port?.rawValue ?? port)
            p.send { [deviceID] in ["k": "hello", "i": deviceID, "a": Lan.addresses(), "port": port] }
            p.send { [weak self] in ["k": "index", "r": self?.index() ?? [:]] }
            onPeers?()
        }
        guard p.trusted else { return }
        switch kind {
        case "ping": p.send { ["k": "pong"] }
        case "index":
            // Built only when it's their turn, so waiting pictures don't fill memory.
            for (id, image) in newer(m["r"] as? [String: [Double]] ?? [:]) { p.send(bulk: image) { [weak self] in self?.message(id, image) } }
            p.send(bulk: true) { ["k": "synced"] }  // after the pictures
        case "rec": if onRecord(m) { send(m, except: p) }  // phones reach each other through the Mac
        case "synced":
            onSynced?()
            for o in peers where o.trusted && o !== p { o.send(bulk: true) { ["k": "synced"] } }  // they got its records too
        default: break
        }
    }

    func send(_ m: [String: Any]) { send(m, except: nil) }
    private func send(_ m: [String: Any], except: Peer?) {
        for p in peers where p.trusted && p !== except { p.send(bulk: m["b"] != nil) { m } }
    }

    /// Phones remember these for when they can't find the Mac by name.
    static func addresses() -> [String] {
        var out: [String] = [], list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return [] }
        defer { freeifaddrs(list) }
        for i in sequence(first: list!, next: { $0.pointee.ifa_next }) {
            guard let a = i.pointee.ifa_addr, a.pointee.sa_family == UInt8(AF_INET),
                  i.pointee.ifa_flags & UInt32(IFF_LOOPBACK) == 0, i.pointee.ifa_flags & UInt32(IFF_UP) != 0 else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(a, socklen_t(a.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = String(cString: host)
            if !ip.hasPrefix("169.254.") { out.append(ip) }
        }
        return out
    }
}

@MainActor
private final class Peer {
    typealias Message = @MainActor () -> [String: Any]?
    var trusted = false
    var name: String?
    var heard = Date()
    var onMessage: (([String: Any]) -> Void)?
    var onClose: (() -> Void)?
    var route: Lan.Route { link.route }
    private let link: Link, keys: Keys
    private var buffer = Data(), parts = Data()
    private var inKey: SymmetricKey?, outKey: SymmetricKey?
    private var inCount: UInt64 = 0, outCount: UInt64 = 0
    private var urgent: [Message] = [], bulk: [Message] = []
    private var current = Data()  // the rest of the big message being sent
    private var busy = false, closed = false

    init(_ l: Link, _ k: Keys) {
        link = l; keys = k
        l.onData = { [weak self] in self?.received($0) }
        l.onClose = { [weak self] in self?.close() }
    }

    func close() {
        guard !closed else { return }
        closed = true
        link.close()
        onClose?()
    }

    private func received(_ d: Data) {
        guard !closed else { return }
        heard = Date()
        buffer.append(d)
        if !parse() { close() }
    }

    /// False when the other side broke the protocol or doesn't have the password.
    private func parse() -> Bool {
        if inKey == nil {
            guard buffer.count >= 20 else { return true }
            guard buffer.prefix(4) == Data("CHK1".utf8) else { return false }
            let theirs = Data(buffer.dropFirst(4).prefix(16)), ours = Data((0..<16).map { _ in UInt8.random(in: 0...255) })
            buffer = Data(buffer.dropFirst(20))
            inKey = lanKey(keys, Data("c".utf8), theirs, ours)
            outKey = lanKey(keys, Data("s".utf8), theirs, ours)
            busy = true
            link.send(ours) { [weak self] in self?.busy = false; self?.pump() }
        }
        while buffer.count >= 4, !closed {
            let n = buffer.prefix(4).reduce(0) { $0 << 8 | Int($1) }
            guard n >= 29, n <= (trusted ? Lan.maxFrame : 4096) else { return false }
            guard buffer.count >= 4 + n else { return true }
            let box = Data(buffer.dropFirst(4).prefix(n))
            buffer = Data(buffer.dropFirst(4 + n))
            guard let sealed = try? AES.GCM.SealedBox(combined: box),
                  let plain = try? AES.GCM.open(sealed, using: inKey!, authenticating: Peer.number(inCount)), let kind = plain.first else { return false }
            inCount += 1
            var body = Data(plain.dropFirst())
            if kind != 0 {
                parts.append(body)
                guard parts.count <= Lan.maxMessage else { return false }
                if kind == 1 { continue }
                body = parts
                parts = Data()
            }
            guard let m = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any] else { return false }
            onMessage?(m)
        }
        return true
    }

    private static func number(_ n: UInt64) -> Data { withUnsafeBytes(of: n.bigEndian) { Data($0) } }

    func send(bulk isBulk: Bool = false, _ m: @escaping Message) {
        if isBulk { bulk.append(m) } else { urgent.append(m) }
        pump()
    }

    private func pump() {
        guard !busy, !closed, let outKey else { return }
        var plain: Data?
        while plain == nil {
            if !urgent.isEmpty {
                if let j = json(urgent.removeFirst()) { plain = [0] + j }
            } else if !current.isEmpty {
                let n = min(current.count, route == .bluetooth ? 8_000 : 256_000)
                plain = [n == current.count ? 2 : 1] + current.prefix(n)
                current = Data(current.dropFirst(n))
            } else if !bulk.isEmpty { current = json(bulk.removeFirst()) ?? Data() } else { return }
        }
        guard let box = try? AES.GCM.seal(plain!, using: outKey, authenticating: Peer.number(outCount)).combined else { close(); return }
        outCount += 1
        busy = true
        link.send(withUnsafeBytes(of: UInt32(box.count).bigEndian) { Data($0) } + box) { [weak self] in
            self?.busy = false
            self?.heard = Date()  // still taking data, so still there
            self?.pump()
        }
    }

    private func json(_ m: Message) -> Data? {
        m().flatMap { try? JSONSerialization.data(withJSONObject: $0, options: .withoutEscapingSlashes) }
    }
}
