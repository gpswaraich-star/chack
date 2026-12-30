import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.List;

/** Aligns, signs and verifies: java -cp apksig.jar Sign.java in.apk out.apk keystore */
public class Sign {
    public static void main(String[] a) throws Exception {
        char[] pw = "chack-local".toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream in = new FileInputStream(a[2])) { ks.load(in, pw); }
        ApkSigner.SignerConfig key = new ApkSigner.SignerConfig.Builder("chack", (PrivateKey) ks.getKey("chack", pw),
                List.of((X509Certificate) ks.getCertificate("chack"))).build();
        new ApkSigner.Builder(List.of(key)).setInputApk(new File(a[0])).setOutputApk(new File(a[1]))
                .setAlignmentPreserved(false).build().sign();
        ApkVerifier.Result r = new ApkVerifier.Builder(new File(a[1])).build().verify();
        if (!r.isVerified()) throw new IllegalStateException("Signature check failed: " + r.getErrors());
    }
}
