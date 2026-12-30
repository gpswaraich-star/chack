import Foundation
import ImageIO
import UniformTypeIdentifiers

struct Picture {
    var data: Data
    var mime: String
    var label: String
    var thumb: String  // small JPEG, base64

    /// Accepts any format macOS can read. Keeps PNG and JPEG as they are when small enough to sync.
    static func make(_ raw: Data) -> Picture? {
        guard let src = CGImageSourceCreateWithData(raw as CFData, nil), let full = CGImageSourceCreateImageAtIndex(src, 0, nil),
              let small = CGImageSourceCreateThumbnailAtIndex(src, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: 240] as CFDictionary),
              let thumb = encode(small, .jpeg, 0.6) else { return nil }
        let type = CGImageSourceGetType(src) as String?
        var data = raw, mime = type == "public.jpeg" ? "image/jpeg" : "image/png"
        if type != "public.png" && type != "public.jpeg" { data = encode(full, .png) ?? Data() }
        for quality in [0.9, 0.6, 0.3] where data.isEmpty || data.count > Vault.maxImage {
            data = encode(full, .jpeg, quality) ?? Data()
            mime = "image/jpeg"
        }
        guard !data.isEmpty, data.count <= Vault.maxImage else { return nil }
        return Picture(data: data, mime: mime, label: "Image \(full.width) × \(full.height)", thumb: thumb.base64EncodedString())
    }

    static func convert(_ data: Data, to type: UTType) -> Data? {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        if CGImageSourceGetType(src) as String? == type.identifier { return data }
        return CGImageSourceCreateImageAtIndex(src, 0, nil).flatMap { encode($0, type) }
    }

    private static func encode(_ image: CGImage, _ type: UTType, _ quality: Double = 1) -> Data? {
        let out = NSMutableData()
        guard let d = CGImageDestinationCreateWithData(out, type.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(d, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        return CGImageDestinationFinalize(d) ? out as Data : nil
    }
}
