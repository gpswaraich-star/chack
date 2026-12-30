package app.chack;

final class Clip {
    final String id, text, device, deviceId;
    final double time;  // ms
    final boolean pinned;
    final String mime, thumb;  // set for images; thumb is a base64 JPEG

    Clip(String id, String text, String device, String deviceId, double time, boolean pinned, String mime, String thumb) {
        this.id = id; this.text = text; this.device = device; this.deviceId = deviceId; this.time = time; this.pinned = pinned;
        this.mime = mime; this.thumb = thumb;
    }

    boolean isImage() { return mime != null; }
}
