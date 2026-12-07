package jp.example.twitch23;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.security.Principal;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;
import java.util.Vector;

import javax.net.ssl.HandshakeCompletedListener;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import org.bouncycastle.crypto.tls.AlertDescription;
import org.bouncycastle.crypto.tls.Certificate;
import org.bouncycastle.crypto.tls.CertificateRequest;
import org.bouncycastle.crypto.tls.CipherSuite;
import org.bouncycastle.crypto.tls.DefaultTlsClient;
import org.bouncycastle.crypto.tls.NameType;
import org.bouncycastle.crypto.tls.ProtocolVersion;
import org.bouncycastle.crypto.tls.ServerName;
import org.bouncycastle.crypto.tls.ServerNameList;
import org.bouncycastle.crypto.tls.TlsAuthentication;
import org.bouncycastle.crypto.tls.TlsClientProtocol;
import org.bouncycastle.crypto.tls.TlsCredentials;
import org.bouncycastle.crypto.tls.TlsExtensionsUtils;
import org.bouncycastle.crypto.tls.TlsFatalAlert;
import org.bouncycastle.crypto.tls.TlsSession;

/** Bouncy Castleで TLS 1.2 + SNI 接続する SSLSocketFactory。 */
public final class Tls12SocketFactory extends SSLSocketFactory {

    private final PemTrustManager trust;
    private final SecureRandom random = new SecureRandom();
    /** ホストごとのTLSセッション。再開できると旧端末のCPU負荷が大きく下がる。 */
    private final Map<String, TlsSession> sessions = new HashMap<String, TlsSession>();

    /** ハンドシェイク(=証明書とホスト名の検証)に成功したセッションだけを通す。 */
    public final HostnameVerifier hostnameVerifier = new HostnameVerifier() {
        public boolean verify(String hostname, SSLSession session) {
            return session instanceof Session
                    && ((Session) session).host.equalsIgnoreCase(hostname);
        }
    };

    public Tls12SocketFactory(PemTrustManager trust) {
        this.trust = trust;
    }

    @Override
    public Socket createSocket(Socket s, String host, int port, boolean autoClose) {
        return new TlsSocket(s, host, port);
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return new TlsSocket(new Socket(host, port), host, port);
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress local, int localPort)
            throws IOException {
        return new TlsSocket(new Socket(host, port, local, localPort), host, port);
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return new TlsSocket(new Socket(host, port), host.getHostName(), port);
    }

    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort)
            throws IOException {
        return new TlsSocket(new Socket(host, port, local, localPort), host.getHostName(), port);
    }

    @Override
    public String[] getDefaultCipherSuites() {
        return new String[] {"TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"};
    }

    @Override
    public String[] getSupportedCipherSuites() {
        return getDefaultCipherSuites();
    }

    private final class Client extends DefaultTlsClient {
        private final String host;
        CertificateException failure;

        Client(String host) {
            this.host = host;
        }

        @Override
        public ProtocolVersion getMinimumVersion() {
            return ProtocolVersion.TLSv12;
        }

        @Override
        public int[] getCipherSuites() {
            return new int[] {
                CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
                CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
                CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
                CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
                CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA,
                CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,
                CipherSuite.TLS_RSA_WITH_AES_128_GCM_SHA256
            };
        }

        @Override
        @SuppressWarnings("unchecked")
        public Hashtable getClientExtensions() throws IOException {
            Hashtable ext = TlsExtensionsUtils.ensureExtensionsInitialised(
                    super.getClientExtensions());
            Vector names = new Vector();
            names.addElement(new ServerName(NameType.host_name, host));
            TlsExtensionsUtils.addServerNameExtension(ext, new ServerNameList(names));
            return ext;
        }

        @Override
        public TlsSession getSessionToResume() {
            synchronized (sessions) {
                TlsSession s = sessions.get(host);
                return s != null && s.isResumable() ? s : null;
            }
        }

        @Override
        public void notifyHandshakeComplete() throws IOException {
            super.notifyHandshakeComplete();
            TlsSession s = context.getResumableSession();
            if (s != null) {
                synchronized (sessions) {
                    sessions.put(host, s);
                }
            }
        }

        public TlsAuthentication getAuthentication() {
            return new TlsAuthentication() {
                public void notifyServerCertificate(Certificate cert) throws IOException {
                    try {
                        trust.verify(cert.getCertificateList(), host);
                    } catch (CertificateException e) {
                        failure = e;
                        throw new TlsFatalAlert(AlertDescription.bad_certificate, e);
                    }
                }

                public TlsCredentials getClientCredentials(CertificateRequest request) {
                    return null;
                }
            };
        }
    }

    private static final class Session implements SSLSession {
        final String host;
        private final int port;
        private final long created = System.currentTimeMillis();

        Session(String host, int port) {
            this.host = host;
            this.port = port;
        }

        public int getApplicationBufferSize() { return 16384; }
        public String getCipherSuite() { return "TLS_BC"; }
        public long getCreationTime() { return created; }
        public byte[] getId() { return new byte[0]; }
        public long getLastAccessedTime() { return created; }
        public java.security.cert.Certificate[] getLocalCertificates() { return null; }
        public Principal getLocalPrincipal() { return null; }
        public int getPacketBufferSize() { return 18443; }
        public javax.security.cert.X509Certificate[] getPeerCertificateChain()
                throws SSLPeerUnverifiedException {
            throw new SSLPeerUnverifiedException("not exposed");
        }
        public java.security.cert.Certificate[] getPeerCertificates()
                throws SSLPeerUnverifiedException {
            throw new SSLPeerUnverifiedException("not exposed");
        }
        public String getPeerHost() { return host; }
        public int getPeerPort() { return port; }
        public Principal getPeerPrincipal() throws SSLPeerUnverifiedException {
            throw new SSLPeerUnverifiedException("not exposed");
        }
        public String getProtocol() { return "TLSv1.2"; }
        public SSLSessionContext getSessionContext() { return null; }
        public Object getValue(String name) { return null; }
        public String[] getValueNames() { return new String[0]; }
        public void invalidate() { }
        public boolean isValid() { return true; }
        public void putValue(String name, Object value) { }
        public void removeValue(String name) { }
    }

    private final class TlsSocket extends SSLSocket {
        private final Socket raw;
        private final String host;
        private final int port;
        private TlsClientProtocol protocol;
        private Session session;
        private boolean closed;

        TlsSocket(Socket raw, String host, int port) {
            this.raw = raw;
            this.host = host;
            this.port = port;
        }

        @Override
        public synchronized void startHandshake() throws IOException {
            if (protocol != null) {
                return;
            }
            TlsClientProtocol p = new TlsClientProtocol(
                    raw.getInputStream(), raw.getOutputStream(), random);
            Client client = new Client(host);
            try {
                p.connect(client);
            } catch (IOException e) {
                synchronized (sessions) {
                    sessions.remove(host);
                }
                if (client.failure != null) {
                    throw new SSLPeerUnverifiedException(client.failure.getMessage());
                }
                throw e;
            }
            protocol = p;
            session = new Session(host, port);
        }

        @Override
        public InputStream getInputStream() throws IOException {
            startHandshake();
            return protocol.getInputStream();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            startHandshake();
            return protocol.getOutputStream();
        }

        @Override
        public SSLSession getSession() {
            try {
                startHandshake();
            } catch (IOException e) {
                return null;
            }
            return session;
        }

        @Override
        public synchronized void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            try {
                if (protocol != null) {
                    protocol.close();
                }
            } catch (IOException ignored) {
                // 相手が先に切断した場合
            } finally {
                raw.close();
            }
        }

        @Override public boolean isConnected() { return raw.isConnected(); }
        @Override public boolean isClosed() { return closed || raw.isClosed(); }
        @Override public boolean isBound() { return raw.isBound(); }
        @Override public boolean isInputShutdown() { return raw.isInputShutdown(); }
        @Override public boolean isOutputShutdown() { return raw.isOutputShutdown(); }
        @Override public InetAddress getInetAddress() { return raw.getInetAddress(); }
        @Override public InetAddress getLocalAddress() { return raw.getLocalAddress(); }
        @Override public int getPort() { return raw.getPort(); }
        @Override public int getLocalPort() { return raw.getLocalPort(); }
        @Override public SocketAddress getRemoteSocketAddress() {
            return raw.getRemoteSocketAddress();
        }
        @Override public SocketAddress getLocalSocketAddress() {
            return raw.getLocalSocketAddress();
        }
        @Override public void setSoTimeout(int t) throws SocketException { raw.setSoTimeout(t); }
        @Override public int getSoTimeout() throws SocketException { return raw.getSoTimeout(); }
        @Override public void setTcpNoDelay(boolean on) throws SocketException {
            raw.setTcpNoDelay(on);
        }

        @Override public String[] getSupportedCipherSuites() {
            return Tls12SocketFactory.this.getSupportedCipherSuites();
        }
        @Override public String[] getEnabledCipherSuites() { return getSupportedCipherSuites(); }
        @Override public void setEnabledCipherSuites(String[] suites) { }
        @Override public String[] getSupportedProtocols() { return new String[] {"TLSv1.2"}; }
        @Override public String[] getEnabledProtocols() { return new String[] {"TLSv1.2"}; }
        @Override public void setEnabledProtocols(String[] protocols) { }
        @Override public void addHandshakeCompletedListener(HandshakeCompletedListener l) { }
        @Override public void removeHandshakeCompletedListener(HandshakeCompletedListener l) { }
        @Override public void setUseClientMode(boolean mode) { }
        @Override public boolean getUseClientMode() { return true; }
        @Override public void setNeedClientAuth(boolean need) { }
        @Override public boolean getNeedClientAuth() { return false; }
        @Override public void setWantClientAuth(boolean want) { }
        @Override public boolean getWantClientAuth() { return false; }
        @Override public void setEnableSessionCreation(boolean flag) { }
        @Override public boolean getEnableSessionCreation() { return true; }
    }
}
