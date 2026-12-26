package libv2ray;


/**
 * FenixVPN SSH: no hay núcleo Xray. El túnel SSH escucha directo en el puerto SOCKS local que usa
 * hev-socks5-tunnel, así que este "núcleo" solo marca el estado y mide el ping por ese SOCKS.
 */
public final class CoreController {
    private final CoreCallbackHandler handler;
    private volatile boolean running;

    CoreController(CoreCallbackHandler handler) {
        this.handler = handler;
    }

    public boolean getIsRunning() { return running; }
    public void setIsRunning(boolean v) { running = v; }

    public void startLoop(String configContent, int tunFd) throws Exception {
        running = true;
        if (handler != null) handler.startup();
    }

    public void stopLoop() throws Exception {
        running = false;
        if (handler != null) handler.shutdown();
    }

    public void registerProcessFinder(ProcessFinder finder) {}

    public String queryAllOutboundTrafficStats() { return ""; }

    public long measureDelay(String url) throws Exception {
        return Libv2ray.httpDelay(url, Integer.getInteger("fenix.socks.port", Libv2ray.socksPort));
    }
}
