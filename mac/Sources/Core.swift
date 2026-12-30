import CommonCrypto
import CryptoKit
import Foundation

// Format shared with android/src/.../Vault.java. Change both together.

struct Keys: Codable, Equatable {
    let enc: Data  // both stay on the device; only someone with the same email and password can make them
    let id: Data

    static func normalize(email: String) -> String {
        email.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    init(email: String, password: String) {
        let pw = Array(password.precomposedStringWithCanonicalMapping.utf8)
        let salt = Array("chack:v1:\(Keys.normalize(email: email))".utf8)
        var master = [UInt8](repeating: 0, count: 32)
        let status = pw.withUnsafeBytes { p in
            CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), p.bindMemory(to: Int8.self).baseAddress, pw.count,
                                 salt, salt.count, CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                                 600_000, &master, 32)
        }
        precondition(status == kCCSuccess, "PBKDF2 failed")
        func sub(_ label: String) -> Data {
            Data(HMAC<SHA256>.authenticationCode(for: Data(label.utf8), using: SymmetricKey(data: master)))
        }
        enc = sub("enc")
        id = sub("id")
    }
}

struct Payload: Codable, Equatable {
    var x: String  // text
    var n: String  // device name
    var i: String  // device id
    var m: String? = nil  // image type; the image itself is a separate file, and x is its label
    var h: String? = nil  // image thumbnail, base64 JPEG
}

enum Vault {
    static let maxBytes = 200_000

    static let maxImage = 6_000_000  // base64 of this fits Lan.maxFrame

    static func imageID(_ data: Data, _ k: Keys) -> String { hex(Data("image\0".utf8) + data, k) }

    static func sealBlob(_ data: Data, id: String, _ k: Keys) throws -> Data {
        try AES.GCM.seal(data, using: SymmetricKey(data: k.enc), authenticating: Data("blob:\(id)".utf8)).combined!
    }

    static func openBlob(_ box: Data, id: String, _ k: Keys) -> Data? {
        guard let box = try? AES.GCM.SealedBox(combined: box) else { return nil }
        return try? AES.GCM.open(box, using: SymmetricKey(data: k.enc), authenticating: Data("blob:\(id)".utf8))
    }

    /// Same text gives the same id on every device, so re-copying moves a clip up instead of duplicating it.
    static func clipID(_ text: String, _ k: Keys) -> String { hex(Data(text.utf8), k) }

    private static func hex(_ data: Data, _ k: Keys) -> String {
        HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: k.id))
            .map { String(format: "%02x", $0) }.joined().prefix(40).description
    }

    static func seal(_ p: Payload, id: String, _ k: Keys) throws -> String {
        let box = try AES.GCM.seal(JSONEncoder().encode(p), using: SymmetricKey(data: k.enc),
                                   authenticating: Data(id.utf8))
        return box.combined!.base64EncodedString()
    }

    static func open(_ c: String, id: String, _ k: Keys) -> Payload? {
        guard let data = Data(base64Encoded: c), let box = try? AES.GCM.SealedBox(combined: data),
              let plain = try? AES.GCM.open(box, using: SymmetricKey(data: k.enc), authenticating: Data(id.utf8))
        else { return nil }
        return try? JSONDecoder().decode(Payload.self, from: plain)
    }
}

struct Session: Codable {
    var email: String
    var keys: Keys
}

struct Clip: Identifiable, Equatable {
    let id: String
    let text: String
    let device: String
    let deviceID: String
    let time: Double  // ms
    let pinned: Bool
    var mime: String? = nil  // set for images
    var thumb: Data? = nil
    var isImage: Bool { mime != nil }
}
