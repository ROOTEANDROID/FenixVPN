package libv2ray;

import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;

/** FenixVPN SSH: reemplazo liviano de la librería Xray (solo lo que la app llama). */
public final class Libv2ray {
    private Libv2ray() {}

    /** Puerto SOCKS local del túnel SSH (lo fija la app al conectar). */
    public static volatile int socksPort = 10808;

    public static void initCoreEnv(String envPath, String key) {}
    public static void reconcileBrowserDialer(String dialerAddr) {}
    public static String checkVersionX() { return "FenixVPN SSH (sin Xray)"; }
    public static CoreController newCoreController(CoreCallbackHandler handler) { return new CoreController(handler); }
    public static long measureOutboundDelay(String config, String url) throws Exception { return -1L; }
    public static String fetchTlsCertSha256(String requestJSON) { return "{\"error\":\"no disponible en FenixVPN SSH\"}"; }
    public static String fetchQuicCertSha256(String requestJSON) { return "{\"error\":\"no disponible en FenixVPN SSH\"}"; }

    static long httpDelay(String url, int port) throws Exception {
        Proxy proxy = new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", port));
        long start = System.currentTimeMillis();
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(proxy);
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            int code = c.getResponseCode();
            if (code != 204 && code != 200 && (code < 300 || code >= 400)) throw new Exception("HTTP " + code);
            return System.currentTimeMillis() - start;
        } finally {
            c.disconnect();
        }
    }
}
