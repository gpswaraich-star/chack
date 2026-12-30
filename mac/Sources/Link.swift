import CoreBluetooth
import Foundation
import Network

/// A two-way byte pipe to one phone.
@MainActor
protocol Link: AnyObject {
    var route: Lan.Route { get }
    var onData: ((Data) -> Void)? { get set }
    var onClose: (() -> Void)? { get set }
    func start()
    /// `done` runs once there's room for more, so a slow link never piles up data.
    func send(_ d: Data, done: @escaping @MainActor () -> Void)
    func close()
}

@MainActor
final class TCPLink: Link {
    let route = Lan.Route.wifi
    var onData: ((Data) -> Void)?
    var onClose: (() -> Void)?
    private let conn: NWConnection
    private var closed = false

    init(_ c: NWConnection) { conn = c }

    func start() {
        conn.stateUpdateHandler = { [weak self] s in
            MainActor.assumeIsolated { if case .failed = s { self?.close() } }
        }
        conn.start(queue: .main)
        read()
    }

    private func read() {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, done, error in
            MainActor.assumeIsolated {
                guard let self, !self.closed else { return }
                if let data { self.onData?(data) }
                if done || error != nil { self.close() } else { self.read() }
            }
        }
    }

    func send(_ d: Data, done: @escaping @MainActor () -> Void) {
        conn.send(content: d, completion: .contentProcessed { error in MainActor.assumeIsolated { if error == nil { done() } } })
    }

    func close() {
        guard !closed else { return }
        closed = true
        conn.cancel()
        onClose?()
    }
}

/// Carries a Bluetooth channel, which arrives as a pair of streams.
@MainActor
final class StreamLink: NSObject, Link, StreamDelegate {
    let route = Lan.Route.bluetooth
    var onData: ((Data) -> Void)?
    var onClose: (() -> Void)?
    private let input: InputStream, output: OutputStream
    private let owner: AnyObject?  // the channel closes when nothing holds on to it
    private var waiting = Data()
    private var done: (@MainActor () -> Void)?
    private var closed = false

    init(_ i: InputStream, _ o: OutputStream, owner: AnyObject?) { input = i; output = o; self.owner = owner }

    func start() {
        for s in [input, output] as [Stream] {
            s.delegate = self
            s.schedule(in: .main, forMode: .common)
            s.open()
        }
    }

    func send(_ d: Data, done: @escaping @MainActor () -> Void) {
        waiting.append(d)
        self.done = done
        flush()
    }

    private func flush() {
        while !waiting.isEmpty, output.hasSpaceAvailable {
            let n = waiting.withUnsafeBytes { output.write($0.bindMemory(to: UInt8.self).baseAddress!, maxLength: min($0.count, 4096)) }
            guard n > 0 else { if n < 0 { close() }; return }
            waiting = Data(waiting.dropFirst(n))
        }
        if waiting.isEmpty, let d = done { done = nil; DispatchQueue.main.async { MainActor.assumeIsolated { d() } } }
    }

    nonisolated func stream(_ s: Stream, handle event: Stream.Event) {
        MainActor.assumeIsolated {
            guard !closed else { return }
            switch event {
            case .hasBytesAvailable:
                var buf = [UInt8](repeating: 0, count: 65536)
                let n = input.read(&buf, maxLength: buf.count)
                if n > 0 { onData?(Data(buf[0..<n])) } else if n < 0 { close() }
            case .hasSpaceAvailable: flush()
            case .endEncountered, .errorOccurred: close()
            default: break
            }
        }
    }

    func close() {
        guard !closed else { return }
        closed = true
        for s in [input, output] as [Stream] { s.delegate = nil; s.close(); s.remove(from: .main, forMode: .common) }
        onClose?()
    }
}

/// Lets a phone connect over Bluetooth, without pairing. The phone finds the service, reads one value (channel number and
/// account tag), then opens that channel. Same constants as android/src/.../Radio.java.
@MainActor
final class Bluetooth: NSObject, CBPeripheralManagerDelegate {
    nonisolated(unsafe) static let service = CBUUID(string: "8E1C6B52-3F0A-4E6B-9C0D-2A7C4B1D9F10")
    nonisolated(unsafe) static let info = CBUUID(string: "8E1C6B52-3F0A-4E6B-9C0D-2A7C4B1D9F11")
    var onLink: ((Link) -> Void)?
    var onProblem: ((String?) -> Void)?
    private let tag: Data
    private var manager: CBPeripheralManager?
    private var psm: CBL2CAPPSM?

    init(tag: Data) { self.tag = tag }

    func start() { manager = CBPeripheralManager(delegate: self, queue: .main) }

    func stop() {
        guard let m = manager else { return }
        manager = nil
        m.delegate = nil
        guard m.state == .poweredOn else { return }
        m.stopAdvertising()
        m.removeAllServices()
        if let psm { m.unpublishL2CAPChannel(psm) }
    }

    nonisolated func peripheralManagerDidUpdateState(_ m: CBPeripheralManager) {
        MainActor.assumeIsolated {
            switch m.state {
            case .poweredOn:
                onProblem?(nil)
                m.removeAllServices()
                m.publishL2CAPChannel(withEncryption: false)  // everything sent is already encrypted
            case .unauthorized: onProblem?("Bluetooth isn't allowed for Chack")
            case .poweredOff: onProblem?("Bluetooth is off")
            case .unsupported: onProblem?("This Mac can't use Bluetooth for Chack")
            default: break
            }
        }
    }

    nonisolated func peripheralManager(_ m: CBPeripheralManager, didPublishL2CAPChannel psm: CBL2CAPPSM, error: Error?) {
        MainActor.assumeIsolated {
            if let error { NSLog("Chack: Bluetooth channel: \(error.localizedDescription)"); return }
            self.psm = psm
            let s = CBMutableService(type: Bluetooth.service, primary: true)
            s.characteristics = [CBMutableCharacteristic(type: Bluetooth.info, properties: .read,
                                                         value: withUnsafeBytes(of: psm.bigEndian) { Data($0) } + tag, permissions: .readable)]
            m.add(s)
        }
    }

    nonisolated func peripheralManager(_ m: CBPeripheralManager, didAdd s: CBService, error: Error?) {
        if let error { NSLog("Chack: Bluetooth service: \(error.localizedDescription)"); return }
        m.stopAdvertising()
        m.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [Bluetooth.service]])
    }

    nonisolated func peripheralManager(_ m: CBPeripheralManager, didOpen channel: CBL2CAPChannel?, error: Error?) {
        MainActor.assumeIsolated {
            guard let channel, let i = channel.inputStream, let o = channel.outputStream else { return }
            onLink?(StreamLink(i, o, owner: channel))
        }
    }
}
