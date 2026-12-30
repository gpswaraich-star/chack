import Foundation
import ImageIO

// "unit" checks the Mac code alone. "serve" plays the Mac for android/tests/LinkTest.java. See test.sh.
@main
enum Tests {
    static var failures = 0
    static func check(_ ok: Bool, _ what: String) {
        print(ok ? "  ok    \(what)" : "  FAIL  \(what)")
        if !ok { failures += 1 }
    }

    @MainActor static func main() async throws {
        setvbuf(stdout, nil, _IOLBF, 0)
        let a = CommandLine.arguments
        if a[1] == "serve" { try await serve(UInt16(a[2])!, URL(fileURLWithPath: a[3])) } else { try await unit(URL(fileURLWithPath: a[2])) }
    }

    @MainActor static func unit(_ dir: URL) async throws {
        let k = Keys(email: " Me@Example.com ", password: "pässword 🐎")
        let id = Vault.clipID("a", k), box = try Vault.seal(Payload(x: "a", n: "n", i: "i"), id: id, k)
        check(Vault.open(box, id: id, k)?.x == "a", "encrypt/decrypt round trip")
        check(Vault.open(box, id: Vault.clipID("b", k), k) == nil, "a box can't be moved to another clip")
        check(Vault.open(box, id: id, Keys(email: "me@example.com", password: "other")) == nil, "wrong password can't decrypt")

        var x = Record(c: "1", t: 10), y = x
        let edits = [Record(p: true, pt: 11), Record(d: 12), Record(c: "2", t: 13), Record(p: true, pt: 14)]
        edits.forEach { x.merge($0) }
        edits.reversed().forEach { y.merge($0) }
        check(x == y && x.alive && x.pinned && x.c == "2", "changes merge the same in any order")

        var noise = [UInt8](repeating: 0, count: 1300 * 1100 * 4)
        arc4random_buf(&noise, noise.count)
        let ctx = CGContext(data: &noise, width: 1300, height: 1100, bitsPerComponent: 8, bytesPerRow: 5200,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        let tiff = NSMutableData(), dest = CGImageDestinationCreateWithData(tiff, "public.tiff" as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
        CGImageDestinationFinalize(dest)
        let pic = Picture.make(tiff as Data)!
        check(pic.mime == "image/png" && pic.data.count > 4_000_000, "Mac screenshot becomes PNG")
        check(Picture.make(Data("not an image".utf8)) == nil, "non-images refused")

        let s = Session(email: "me@example.com", keys: k)
        let e = Engine(deviceID: "m", deviceName: "Mac", folder: dir, port: 47898)
        e.resume(s)
        check(!e.add(" \n") && !e.add(String(repeating: "x", count: Vault.maxBytes + 1)), "blank and oversized text ignored")
        e.add("secret words"); e.add(pic)
        let shot = e.clips[0]
        e.setPinned(e.clips[1], true)
        func history() -> URL { dir.appendingPathComponent(try! FileManager.default.contentsOfDirectory(atPath: dir.path).first { $0.hasPrefix("history") }!) }
        let files = [history(), dir.appendingPathComponent("images/\(shot.id)")]
        let raw = try files.map { try Data(contentsOf: $0) }
        check(raw[0].range(of: Data("secret".utf8)) == nil && raw[1].range(of: pic.data.prefix(64)) == nil, "files on disk are encrypted")
        let again = Engine(deviceID: "m", deviceName: "Mac", folder: dir, port: 47897)
        again.resume(s)
        check(again.clips == e.clips && again.clips[1].pinned && again.image(shot.id) == pic.data, "history and images survive a restart")
        let new = Keys(email: "me@example.com", password: "brand new password")
        var savedKeys: Keys?
        again.onSession = { _ in false }
        let refused = await again.changePassword("brand new password")
        check(!refused && again.clips == e.clips, "a password change that can't be saved changes nothing")
        again.onSession = { savedKeys = $0?.keys; return true }
        let changedOK = await again.changePassword("brand new password")
        func summary(_ x: Engine) -> [String] { x.clips.map { "\($0.text) \($0.time) \($0.pinned) \($0.device)" } }
        check(changedOK && savedKeys == new && summary(again) == summary(e) && again.clips[0].id == Vault.imageID(pic.data, new)
              && again.image(again.clips[0].id) == pic.data, "changing the password keeps clips, pins and pictures")
        let after = Engine(deviceID: "m", deviceName: "Mac", folder: dir, port: 47896)
        after.resume(Session(email: "me@example.com", keys: new))
        check(after.clips == again.clips && !FileManager.default.fileExists(atPath: files[0].path) && !FileManager.default.fileExists(atPath: files[1].path),
              "and nothing is left under the old password")
        let kept = after.clips[0], keptFile = dir.appendingPathComponent("images/\(kept.id)")
        after.delete(kept)
        check(!FileManager.default.fileExists(atPath: keptFile.path), "deleting removes the image file")
        let start = after.clock(), dayMs = 86_400_000.0
        after.add("old"); after.add("old but pinned"); after.add("unpinned late")
        after.clips.filter { $0.text != "old" }.forEach { after.setPinned($0, true) }
        after.clock = { start + 29 * dayMs }
        after.add("newer")
        after.setPinned(after.clips.first { $0.text == "unpinned late" }!, false)
        check(after.clips.contains { $0.text == "old" }, "29 days later everything is still there")
        after.clock = { start + 31 * dayMs }
        after.add("today")
        check(Set(after.clips.map(\.text)).isSuperset(of: ["today", "newer", "unpinned late", "old but pinned"]) && !after.clips.contains { $0.text == "old" },
              "after 30 days only unpinned clips vanish")
        let last = history()
        after.unlink()
        check(!FileManager.default.fileExists(atPath: last.path), "unlinking erases the history file")
        check(!Lan.addresses().contains("127.0.0.1"), "own addresses listed: \(Lan.addresses().count)")
        print(failures == 0 ? "All passed" : "\(failures) failed")
        exit(failures == 0 ? 0 : 1)
    }

    /// Obeys copies that arrive: "do pin X", "do delete X", "do list". Echoes images with one byte changed.
    @MainActor static func serve(_ port: UInt16, _ dir: URL) async throws {
        Engine.keepRecent = 50; Engine.keepImages = 20  // small enough to reach in a test
        let mac = Engine(deviceID: "mac-test", deviceName: "Mac", folder: dir, port: port)
        mac.onRemoteCopy = { clip in
            let w = clip.text.split(separator: " ", maxSplits: 2).map(String.init)
            if clip.isImage, var d = mac.image(clip.id) {
                d[0] ^= 1
                mac.add(Picture(data: d, mime: "image/png", label: "back", thumb: ""))
            } else if w.first == "do", w[1] == "list" {
                mac.add("list: " + mac.clips.filter { !$0.text.hasPrefix("do ") && !$0.text.hasPrefix("list: ") }.map(\.text).joined(separator: ","))
            } else if w.first == "do", w[1] == "password" { Task { _ = await mac.changePassword(w[2]) }
            } else if w.first == "do", let c = mac.clips.first(where: { $0.text == w[2] }) {
                w[1] == "pin" ? mac.setPinned(c, true) : mac.delete(c)
            } else if clip.text == "hi" { mac.add("mac got: hi") }
        }
        mac.resume(Session(email: "lan@example.com", keys: Keys(email: "lan@example.com", password: "same password")))
        mac.add("mac before")
        // The next port up feeds connections through the Bluetooth code path (streams instead of a network connection).
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        var on: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &on, 4)
        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET); addr.sin_port = (port + 1).bigEndian; addr.sin_addr.s_addr = inet_addr("127.0.0.1")
        let bound = withUnsafePointer(to: &addr) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(fd, $0, 16) } }
        precondition(bound == 0 && listen(fd, 4) == 0)
        let src = DispatchSource.makeReadSource(fileDescriptor: fd, queue: .main)
        src.setEventHandler {
            let c = accept(fd, nil, nil)
            var i: Unmanaged<CFReadStream>?, o: Unmanaged<CFWriteStream>?
            CFStreamCreatePairWithSocket(nil, c, &i, &o)
            let input = i!.takeRetainedValue() as InputStream, output = o!.takeRetainedValue() as OutputStream
            input.setProperty(true, forKey: .init(kCFStreamPropertyShouldCloseNativeSocket as String))
            MainActor.assumeIsolated { mac.accept(StreamLink(input, output, owner: nil)) }
        }
        src.resume()
        print("serving")
        try await Task.sleep(nanoseconds: 90_000_000_000)
        src.cancel()
    }
}
