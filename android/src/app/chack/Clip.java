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

    /** The web address if that's all this clip is, otherwise null. */
    String link() {
        String t = text.trim();
        if (isImage() || t.length() > 4000) return null;
        if (t.matches("(?i)https?://[^\\s/]+\\S*")) return t.replaceFirst("(?i)^http", "http");  // Android wants lower case
        return t.matches("(?i)www\\.[^\\s/]+\\.\\S+") ? "https://" + t : null;
    }

    boolean isImage() { return mime != null; }
}
