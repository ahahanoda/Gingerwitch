package jp.example.twitch23;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.X509TrustManager;

import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Certificate;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.Extensions;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.crypto.Digest;
import org.bouncycastle.crypto.Signer;
import org.bouncycastle.crypto.digests.SHA1Digest;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.digests.SHA384Digest;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.signers.DSADigestSigner;
import org.bouncycastle.crypto.signers.ECDSASigner;
import org.bouncycastle.crypto.signers.RSADigestSigner;
import org.bouncycastle.crypto.util.PublicKeyFactory;
import org.bouncycastle.util.encoders.Base64;

/**
 * cacert.pem (Mozillaルート証明書) を信頼の起点にするTrustManager。
 * Android 2.3の古いX.509実装に頼らず、検証はすべて同梱のBouncy Castleで行う。
 * 失効確認(CRL/OCSP)はしない。
 */
public final class PemTrustManager implements X509TrustManager {

    private final Map<X500Name, List<Certificate>> roots =
            new HashMap<X500Name, List<Certificate>>();

    public PemTrustManager(InputStream pem) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(pem, "US-ASCII"));
        StringBuilder b64 = null;
        String line;
        while ((line = r.readLine()) != null) {
            if (line.startsWith("-----BEGIN CERTIFICATE")) {
                b64 = new StringBuilder();
            } else if (line.startsWith("-----END CERTIFICATE") && b64 != null) {
                Certificate c = Certificate.getInstance(Base64.decode(b64.toString()));
                List<Certificate> list = roots.get(c.getSubject());
                if (list == null) {
                    list = new ArrayList<Certificate>();
                    roots.put(c.getSubject(), list);
                }
                list.add(c);
                b64 = null;
            } else if (b64 != null) {
                b64.append(line.trim());
            }
        }
        r.close();
        if (roots.isEmpty()) {
            throw new IOException("cacert.pem に証明書がありません");
        }
    }

    /** サーバー証明書チェーンとホスト名を検証する。失敗したら例外。 */
    public void verify(Certificate[] chain, String host) throws CertificateException {
        if (chain == null || chain.length == 0) {
            throw new CertificateException("証明書がありません");
        }
        Certificate leaf = chain[0];
        checkDate(leaf);
        checkCritical(leaf);
        checkServerAuth(leaf);
        if (host != null) {
            checkHost(leaf, host);
        }
        if (!buildPath(leaf, chain, new boolean[chain.length], 0)) {
            throw new CertificateException("信頼できない証明書チェーン: " + leaf.getSubject());
        }
    }

    private boolean buildPath(Certificate current, Certificate[] chain, boolean[] used, int depth) {
        List<Certificate> candidates = roots.get(current.getIssuer());
        if (candidates != null) {
            for (Certificate root : candidates) {
                if (isDateValid(root) && isSignedBy(current, root)) {
                    return true;
                }
            }
        }
        for (int i = 1; i < chain.length; i++) {
            Certificate ca = chain[i];
            if (used[i] || !ca.getSubject().equals(current.getIssuer())) {
                continue;
            }
            if (!isDateValid(ca) || !isUsableCa(ca, depth) || !isSignedBy(current, ca)) {
                continue;
            }
            used[i] = true;
            if (buildPath(ca, chain, used, depth + 1)) {
                return true;
            }
            used[i] = false;
        }
        return false;
    }

    private static boolean isUsableCa(Certificate ca, int intermediatesBelow) {
        Extensions ext = ca.getTBSCertificate().getExtensions();
        if (ext == null) {
            return false;
        }
        BasicConstraints bc = BasicConstraints.fromExtensions(ext);
        if (bc == null || !bc.isCA()) {
            return false;
        }
        if (bc.getPathLenConstraint() != null
                && bc.getPathLenConstraint().intValue() < intermediatesBelow) {
            return false;
        }
        KeyUsage ku = KeyUsage.fromExtensions(ext);
        if (ku != null && !ku.hasUsages(KeyUsage.keyCertSign)) {
            return false;
        }
        try {
            checkCritical(ca);
        } catch (CertificateException e) {
            return false;
        }
        return true;
    }

    /** 解釈できないcritical拡張(nameConstraints等)があれば拒否する。 */
    private static void checkCritical(Certificate c) throws CertificateException {
        Extensions ext = c.getTBSCertificate().getExtensions();
        if (ext == null) {
            return;
        }
        for (ASN1ObjectIdentifier oid : ext.getCriticalExtensionOIDs()) {
            if (!oid.equals(Extension.basicConstraints)
                    && !oid.equals(Extension.keyUsage)
                    && !oid.equals(Extension.extendedKeyUsage)
                    && !oid.equals(Extension.subjectAlternativeName)
                    && !oid.equals(Extension.certificatePolicies)) {
                throw new CertificateException("未対応のcritical拡張: " + oid);
            }
        }
    }

    private static void checkServerAuth(Certificate leaf) throws CertificateException {
        Extensions ext = leaf.getTBSCertificate().getExtensions();
        if (ext == null) {
            return;
        }
        ExtendedKeyUsage eku = ExtendedKeyUsage.fromExtensions(ext);
        if (eku != null && !eku.hasKeyPurposeId(KeyPurposeId.id_kp_serverAuth)) {
            throw new CertificateException("サーバー認証用の証明書ではありません");
        }
    }

    private static boolean isSignedBy(Certificate cert, Certificate issuer) {
        try {
            ASN1ObjectIdentifier alg = cert.getSignatureAlgorithm().getAlgorithm();
            Signer signer;
            if (alg.equals(PKCSObjectIdentifiers.sha256WithRSAEncryption)) {
                signer = new RSADigestSigner(new SHA256Digest());
            } else if (alg.equals(PKCSObjectIdentifiers.sha384WithRSAEncryption)) {
                signer = new RSADigestSigner(new SHA384Digest());
            } else if (alg.equals(PKCSObjectIdentifiers.sha512WithRSAEncryption)) {
                signer = new RSADigestSigner(new SHA512Digest());
            } else if (alg.equals(PKCSObjectIdentifiers.sha1WithRSAEncryption)) {
                signer = new RSADigestSigner(new SHA1Digest());
            } else {
                Digest d;
                if (alg.equals(X9ObjectIdentifiers.ecdsa_with_SHA256)) {
                    d = new SHA256Digest();
                } else if (alg.equals(X9ObjectIdentifiers.ecdsa_with_SHA384)) {
                    d = new SHA384Digest();
                } else if (alg.equals(X9ObjectIdentifiers.ecdsa_with_SHA512)) {
                    d = new SHA512Digest();
                } else {
                    return false;
                }
                signer = new DSADigestSigner(new ECDSASigner(), d);
            }
            signer.init(false, PublicKeyFactory.createKey(issuer.getSubjectPublicKeyInfo()));
            byte[] tbs = cert.getTBSCertificate().getEncoded("DER");
            signer.update(tbs, 0, tbs.length);
            return signer.verifySignature(cert.getSignature().getBytes());
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isDateValid(Certificate c) {
        Date now = new Date();
        return !now.before(c.getStartDate().getDate()) && !now.after(c.getEndDate().getDate());
    }

    private static void checkDate(Certificate c) throws CertificateException {
        if (!isDateValid(c)) {
            throw new CertificateException("証明書の期限外です。端末の日付と時刻を確認してください");
        }
    }

    private static void checkHost(Certificate leaf, String host) throws CertificateException {
        Extensions ext = leaf.getTBSCertificate().getExtensions();
        Extension san = ext == null ? null : ext.getExtension(Extension.subjectAlternativeName);
        if (san != null) {
            String h = host.toLowerCase(Locale.US);
            for (GeneralName n : GeneralNames.getInstance(san.getParsedValue()).getNames()) {
                if (n.getTagNo() == GeneralName.dNSName
                        && matches(n.getName().toString().toLowerCase(Locale.US), h)) {
                    return;
                }
            }
        }
        throw new CertificateException("ホスト名が一致しません: " + host);
    }

    private static boolean matches(String pattern, String host) {
        if (!pattern.startsWith("*.")) {
            return pattern.equals(host);
        }
        int dot = host.indexOf('.');
        return dot > 0 && host.substring(dot).equals(pattern.substring(1))
                && pattern.indexOf('.', 2) > 0;
    }

    public void checkServerTrusted(X509Certificate[] chain, String authType)
            throws CertificateException {
        if (chain == null) {
            throw new CertificateException("証明書がありません");
        }
        Certificate[] converted = new Certificate[chain.length];
        for (int i = 0; i < chain.length; i++) {
            converted[i] = Certificate.getInstance(chain[i].getEncoded());
        }
        verify(converted, null);
    }

    public void checkClientTrusted(X509Certificate[] chain, String authType)
            throws CertificateException {
        throw new CertificateException("クライアント認証は未対応です");
    }

    public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
    }
}
