// 业务逻辑
package com.youlong.hd;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.nio.charset.StandardCharsets;









public final class MdnsSuppressor {

    private static final String TAG = "MdnsSuppressor";
    private static final int MDNS_PORT = 5353;
    private static final String MDNS_GROUP = "224.0.0.251";
    private static final String CONNECT_TYPE = "_adb-tls-connect._tcp.local";
    private static final String PAIR_TYPE = "_adb-tls-pairing._tcp.local";

    private final Context context;
    private volatile boolean running;
    private Thread thread;
    private MulticastSocket socket;
    private WifiManager.MulticastLock lock;

    private volatile String targetName;
    private volatile String targetHostName;
    private volatile int replacementPort = -1;
    private volatile byte[] replacementAddress;
    private volatile int targetRealPort = -1;

    private volatile String pairInstance;
    private volatile String pairHostName;
    private volatile int pairPort = -1;
    private volatile byte[] pairAddress;
    private volatile int pairRealPort = -1;

    public MdnsSuppressor(Context context) {
        this.context = context.getApplicationContext();
    }

    public void setTarget(String serviceName, String hostName, int fakePort, byte[] fakeAddress) {
        setTarget(serviceName, hostName, fakePort, fakeAddress, -1);
    }

    public void setTarget(String serviceName, String hostName, int fakePort, byte[] fakeAddress,
                          int realPort) {
        targetName = serviceName;
        targetHostName = hostName;
        replacementPort = fakePort;
        replacementAddress = fakeAddress;
        targetRealPort = realPort;
    }

    public void setPairTarget(String serviceName, String hostName, int fakePort, byte[] fakeAddress) {
        setPairTarget(serviceName, hostName, fakePort, fakeAddress, -1);
    }

    public void setPairTarget(String serviceName, String hostName, int fakePort, byte[] fakeAddress,
                              int realPort) {
        pairInstance = serviceName;
        pairHostName = hostName;
        pairPort = fakePort;
        pairAddress = fakeAddress;
        pairRealPort = realPort;
    }

    public void clearPairTarget() {
        pairInstance = null;
        pairHostName = null;
        pairPort = -1;
        pairAddress = null;
        pairRealPort = -1;
    }

    public void start() {
        if (running) return;
        running = true;
        try {
            WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                lock = wifi.createMulticastLock(TAG);
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            socket = new MulticastSocket(MDNS_PORT);
            socket.setReuseAddress(true);
            socket.setTimeToLive(255);
            socket.joinGroup(InetAddress.getByName(MDNS_GROUP));
        } catch (Throwable tr) {
            Log.w(TAG, "mDNS socket 初始化失败", tr);
            running = false;
            return;
        }

        thread = new Thread(() -> {
            byte[] rbuf = new byte[2048];
            DatagramPacket incoming = new DatagramPacket(rbuf, rbuf.length);
            long lastBroadcast = 0L;
            while (running) {
                String cn = targetName;
                String ch = targetHostName;
                int cp = replacementPort;
                byte[] ca = replacementAddress;
                int crp = targetRealPort;
                boolean cReady = cn != null && !cn.isEmpty()
                        && ch != null && !ch.isEmpty()
                        && cp > 0 && ca != null && ca.length == 4;

                String pn = pairInstance;
                String ph = pairHostName;
                int pp = pairPort;
                byte[] pa = pairAddress;
                int prp = pairRealPort;
                boolean pReady = pn != null && !pn.isEmpty()
                        && ph != null && !ph.isEmpty()
                        && pp > 0 && pa != null && pa.length == 4;

                if (cReady || pReady) {
                    try {
                        socket.setSoTimeout(120);
                        incoming.setLength(rbuf.length);
                        socket.receive(incoming);
                        int len = incoming.getLength();
                        if (cReady && isQueryFor(rbuf, len, "_adb-tls-connect", cn)) {
                            sendSpoof(CONNECT_TYPE, cn, ch, cp, ca, crp, true);
                        }
                        if (pReady && isQueryFor(rbuf, len, "_adb-tls-pairing", pn)) {
                            sendSpoof(PAIR_TYPE, pn, ph, pp, pa, prp, true);
                        }
                    } catch (java.net.SocketTimeoutException ignored) {
                        
                    } catch (Throwable tr) {
                        if (running) Log.w(TAG, "接收 mDNS 查询失败", tr);
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastBroadcast >= 1000L) {
                        lastBroadcast = now;
                        try {
                            
                            
                            if (cReady) sendSpoof(CONNECT_TYPE, cn, ch, cp, ca, crp, false);
                            if (pReady) sendSpoof(PAIR_TYPE, pn, ph, pp, pa, prp, false);
                        } catch (Throwable tr) {
                            if (running) Log.w(TAG, "发送 mDNS spoof 失败", tr);
                        }
                    }
                } else {
                    try { Thread.sleep(200); } catch (InterruptedException e) { break; }
                }
            }
        }, "phoenix-mdns-spoof");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        try { if (socket != null) socket.close(); } catch (Throwable ignored) {}
        socket = null;
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Throwable ignored) {}
        lock = null;
    }

    
    private void sendSpoof(String type, String instance, String host, int port, byte[] addr,
                           int goodbyePort, boolean includeGoodbye)
            throws Exception {
        if (includeGoodbye) {
            
            int gp = goodbyePort > 0 ? goodbyePort : port;
            byte[] bye = buildSpoof(type, instance, host, gp, addr, 0);
            socket.send(new DatagramPacket(bye, bye.length,
                    InetAddress.getByName(MDNS_GROUP), MDNS_PORT));
        }
        byte[] pkt = buildSpoof(type, instance, host, port, addr, 120);
        socket.send(new DatagramPacket(pkt, pkt.length,
                InetAddress.getByName(MDNS_GROUP), MDNS_PORT));
    }

    
    private static boolean isQueryFor(byte[] buf, int len, String typeMarker, String instance) {
        if (len < 12) return false;
        int flags = ((buf[2] & 0xff) << 8) | (buf[3] & 0xff);
        if ((flags & 0x8000) != 0) return false;
        int qd = ((buf[4] & 0xff) << 8) | (buf[5] & 0xff);
        if (qd <= 0) return false;
        String text = new String(buf, 0, len, StandardCharsets.ISO_8859_1);
        return text.contains(typeMarker)
                || (instance != null && !instance.isEmpty() && text.contains(instance));
    }

    private byte[] buildSpoof(String type, String instance, String hostName, int port,
                              byte[] addr, int ttl) throws Exception {
        String instanceFqdn = instance + "." + type;
        String hostFqdn = normalizeHost(hostName);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        writeShort(out, 0);       
        writeShort(out, 0x8400);  
        writeShort(out, 0);       
        writeShort(out, 3);       
        writeShort(out, 0);       
        writeShort(out, 0);       

        
        writeName(out, type);
        writeShort(out, 12);
        writeShort(out, 1);
        writeInt(out, ttl);
        ByteArrayOutputStream ptr = new ByteArrayOutputStream();
        writeName(ptr, instanceFqdn);
        writeShort(out, ptr.size());
        out.write(ptr.toByteArray());

        
        writeName(out, instanceFqdn);
        writeShort(out, 33);
        writeShort(out, 1);
        writeInt(out, ttl);
        ByteArrayOutputStream srv = new ByteArrayOutputStream();
        writeShort(srv, 0);       
        writeShort(srv, 0);       
        writeShort(srv, port);
        writeName(srv, hostFqdn);
        writeShort(out, srv.size());
        out.write(srv.toByteArray());

        
        writeName(out, hostFqdn);
        writeShort(out, 1);
        writeShort(out, 1);
        writeInt(out, ttl);
        writeShort(out, 4);
        out.write(addr, 0, 4);
        return out.toByteArray();
    }

    private static String normalizeHost(String host) {
        String h = host.trim();
        if (h.endsWith(".")) return h;
        return h + ".";
    }

    private static void writeShort(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeInt(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xff);
        out.write((v >>> 16) & 0xff);
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeName(ByteArrayOutputStream out, String name) {
        String[] parts = name.split("\\.");
        for (String p : parts) {
            if (p.isEmpty()) continue;
            byte[] b = p.getBytes(StandardCharsets.UTF_8);
            if (b.length > 63) b = java.util.Arrays.copyOf(b, 63);
            out.write(b.length);
            out.write(b, 0, b.length);
        }
        out.write(0);
    }
}
