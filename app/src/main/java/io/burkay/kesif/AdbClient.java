package io.burkay.kesif;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Minimal ADB istemcisi (TCP, adbd'nin dinledigi IP:port).
 * Yoldas'in yardimcisiyla ayni islevi gorur: kurulum, ayar degistirme, uygulamayi
 * yeniden baslatma. Araçta "Wireless adb debug" acik + bir kez "Her zaman izin ver"
 * yeterlidir.
 *
 * NOT: Bilincli olarak "shell_v2"/"exec" feature'lari beyan edilmez; klasik
 * "shell:" protokolu kullanilir. Uzun komutlar icin okuma zaman asimi her komutta
 * ayarlanir (eskiden baglanti zaman asimina sabitliydi ve pm install kesiliyordu).
 */
public final class AdbClient {

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int A_STLS = 0x534c5453;

    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_PUBKEY = 3;

    private static final int A_VERSION = 0x01000001;
    private static final int MAXDATA = 256 * 1024;
    private static final int DEFAULT_TIMEOUT = 30000;
    private static final int PUSH_CHUNK = 32 * 1024;
    private Socket sock;
    private InputStream in;
    private OutputStream out;
    private String status = "kapali";
    private String host = "";
    private int port = 0;
    private int nextLocal = 1;
    private int maxPayload = 4096;
    private boolean pubkeySent = false;
    private boolean sigSent = false;
    /** Son read() zaman asimiyla mi kesildi (durum mesaji icin). */
    private boolean readTimedOut = false;

    public String status() {
        return status;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public boolean connected() {
        return sock != null && sock.isConnected() && !sock.isClosed();
    }

    /** 127.0.0.1:5555'e baglan ve el sikis. */
    public synchronized boolean connect(AdbKey key, int timeoutMs) {
        return connect(key, "127.0.0.1", 5555, timeoutMs);
    }

    /** Belirtilen host:port'taki adbd'ye baglan. */
    public synchronized boolean connect(AdbKey key, int port, int timeoutMs) {
        return connect(key, "127.0.0.1", port, timeoutMs);
    }

    /** Belirtilen host:port'taki adbd'ye baglan (Wi-Fi IP'si dahil). */
    public synchronized boolean connect(AdbKey key, String host, int port, int timeoutMs) {
        close();
        pubkeySent = false;
        sigSent = false;
        this.host = host == null ? "" : host;
        this.port = port;
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress(this.host, port), timeoutMs);
            sock.setTcpNoDelay(true);
            sock.setSoTimeout(timeoutMs);
            in = sock.getInputStream();
            out = sock.getOutputStream();

            // Feature BEYAN ETME: klasik "shell:" protokolu kullaniyoruz.
            send(A_CNXN, A_VERSION, MAXDATA, "host::\0".getBytes(StandardCharsets.UTF_8));

            while (true) {
                Packet p = read();
                if (p == null) {
                    status = pubkeySent ? "onay bekleniyor (aracta izin ver)"
                            : (readTimedOut ? "zaman asimi" : "yanit yok");
                    close();
                    return false;
                }
                if (p.cmd == A_CNXN) {
                    status = "bagli";
                    // Cihazin bildirdigi max paket boyutunu asma (eski adbd 4096).
                    if (p.arg1 > 0) maxPayload = Math.min(MAXDATA, p.arg1);
                    // Uzun shell komutlari icin makul varsayilan; shell() kendi
                    // zaman asimini komut basina ayarlar.
                    try {
                        sock.setSoTimeout(DEFAULT_TIMEOUT);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
                if (p.cmd == A_AUTH) {
                    if (p.arg0 == AUTH_TOKEN) {
                        if (key == null) {
                            status = "anahtar yok";
                            close();
                            return false;
                        }
                        // 1) Once imzayi SADECE BIR KEZ dene (onceden onaylanmis anahtar).
                        if (!sigSent) {
                            sigSent = true;
                            byte[] sig = key.sign(p.data);
                            if (sig != null) {
                                send(A_AUTH, AUTH_SIGNATURE, 0, sig);
                                continue;
                            }
                        }
                        // 2) Imza taninmadi -> acik anahtari gonder, kullanici onaylasin.
                        if (!pubkeySent) {
                            pubkeySent = true;
                            send(A_AUTH, AUTH_PUBKEY, 0, key.publicKeyPayload());
                            status = "onay bekleniyor (aracta izin ver)";
                            try {
                                sock.setSoTimeout(120000); // onay icin 2 dk bekle
                            } catch (Throwable ignored) {
                            }
                            continue;
                        }
                        status = "onay verilmedi (aracta 'Her zaman izin ver')";
                        close();
                        return false;
                    }
                    status = "izin bekleniyor (aracta onayla)";
                    close();
                    return false;
                }
                if (p.cmd == A_STLS) {
                    status = "TLS gerekli (desteklenmiyor)";
                    close();
                    return false;
                }
                // diger paketleri yoksay
            }
        } catch (java.net.SocketTimeoutException te) {
            status = pubkeySent ? "onay bekleniyor (aracta izin ver)" : "zaman asimi";
            close();
            return false;
        } catch (Throwable t) {
            status = "hata: " + t.getClass().getSimpleName();
            close();
            return false;
        }
    }

    /** Baglanti gercekten calisiyor mu (tek tur echo). */
    public synchronized boolean ping() {
        String r = shell("true", 4000);
        return r != null && connected();
    }

    /** "shell:<cmd>" calistirir ve ciktiyi dondurur. */
    public synchronized String shell(String command, int timeoutMs) {
        if (!connected()) return null;
        final int local = nextLocal++;
        int savedTimeout = DEFAULT_TIMEOUT;
        try {
            savedTimeout = sock.getSoTimeout();
        } catch (Throwable ignored) {
        }
        try {
            // Asil onemli duzeltme: okuma zaman asimi komut suresine gore.
            try {
                sock.setSoTimeout((int) Math.max(1000, Math.min((long) timeoutMs, (long) Integer.MAX_VALUE)));
            } catch (Throwable ignored) {
            }
            byte[] payload = ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8);
            send(A_OPEN, local, 0, payload);

            ByteArrayOutputStream acc = new ByteArrayOutputStream();
            long deadline = System.currentTimeMillis() + timeoutMs;
            int remote = -1;
            while (System.currentTimeMillis() < deadline) {
                Packet p = read();
                if (p == null) break;
                if (p.cmd == A_OKAY) {
                    // Cihazdan gelen OKAY: arg0 = cihaz tarafi id, arg1 = bizim local id
                    if (p.arg1 == local) {
                        remote = p.arg0;
                        continue;
                    }
                } else if (p.cmd == A_WRTE) {
                    if (p.arg1 == local) {
                        if (p.data != null) acc.write(p.data, 0, p.data.length);
                        send(A_OKAY, local, remote >= 0 ? remote : p.arg0, null);
                        continue;
                    }
                } else if (p.cmd == A_CLSE) {
                    if (p.arg1 == local) break;
                    continue;
                }
                // diger stream/paketleri yoksay
            }
            return new String(acc.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            status = "shell hata: " + t.getClass().getSimpleName();
            return null;
        } finally {
            try {
                sock.setSoTimeout(savedTimeout);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Tek satir sonuc (pratik yardimci). */
    public String shellLine(String command, int timeoutMs) {
        String r = shell(command, timeoutMs);
        if (r == null) return null;
        r = r.trim();
        int nl = r.indexOf('\n');
        return nl >= 0 ? r.substring(0, nl).trim() : r;
    }

    /**
     * Dosyayi cihaza kopyalar.
     *
     * "exec:" servisi (adb exec-out/exec-in karsiligi) kullanilir; boylece
     * terminal (PTY) donusumu olmadan ikili veri bozulmadan aktarilir.
     * Hedef olarak shell uid'inin yazabildigi /data/local/tmp kullanilir.
     *
     * @return aktarim ve boyut dogrulamasi basariliysa true
     */
    public synchronized boolean push(File file, String remotePath, int timeoutMs) {
        if (!connected() || file == null || !file.isFile() || remotePath == null || remotePath.isEmpty()) {
            return false;
        }
        final int local = nextLocal++;
        int savedTimeout = DEFAULT_TIMEOUT;
        try {
            savedTimeout = sock.getSoTimeout();
        } catch (Throwable ignored) {
        }
        boolean ok = false;
        FileInputStream fis = null;
        try {
            try {
                sock.setSoTimeout((int) Math.max(2000, Math.min((long) timeoutMs, (long) Integer.MAX_VALUE)));
            } catch (Throwable ignored) {
            }
            // Tek tirnakli guvenli yol; hedef adlarda bosluk olsa da calisir.
            String cmd = "exec:sh -c \"cat > '" + remotePath.replace("'", "'\\''") + "'\"";
            send(A_OPEN, local, 0, cmd.getBytes(StandardCharsets.UTF_8));

            long deadline = System.currentTimeMillis() + timeoutMs;
            int remote = waitRemote(local, deadline);
            if (remote < 0) {
                ok = false;
                return false;
            }

            fis = new FileInputStream(file);
            int chunkSize = Math.max(1024, Math.min(PUSH_CHUNK, maxPayload));
            byte[] buf = new byte[chunkSize];
            int n;
            int chunks = 0;
            while ((n = fis.read(buf)) > 0) {
                if (System.currentTimeMillis() > deadline) {
                    ok = false;
                    return false;
                }
                byte[] chunk = new byte[n];
                System.arraycopy(buf, 0, chunk, 0, n);
                send(A_WRTE, local, remote, chunk);
                // Her parcada beklemek yerine periyodik olarak akislari bosalt.
                if (++chunks % 8 == 0) drain(local, remote);
            }
            // stdin'i kapat -> cat dosyayi bitirsin
            send(A_CLSE, local, remote, null);
            // Cikis paketlerini kisa sure bosalt
            drain(local, remote);
            ok = true;
        } catch (Throwable t) {
            status = "push hata: " + t.getClass().getSimpleName();
            ok = false;
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (Throwable ignored) {
                }
            }
            try {
                sock.setSoTimeout(savedTimeout);
            } catch (Throwable ignored) {
            }
        }
        // Boyut dogrulama: shell tarafinda gercekten yazildi mi?
        // cat hala yaziyor olabilir; kisa araliklarla birkac kez dene.
        if (ok) {
            long target = file.length();
            long remoteSize = -1;
            String safe = remotePath.replace("'", "'\\''");
            for (int i = 0; i < 6 && remoteSize != target; i++) {
                String size = shellLine("stat -c %s '" + safe + "'", 8000);
                try {
                    if (size != null) remoteSize = Long.parseLong(size.trim());
                } catch (Throwable ignored) {
                }
                if (remoteSize != target) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
            ok = remoteSize == target;
        }
        return ok;
    }

    /** ACK/veri paketlerini kisa sure bosaltir. */
    private void drain(int local, int remote) {
        long until = System.currentTimeMillis() + 2500;
        try {
            int old = sock.getSoTimeout();
            sock.setSoTimeout(150);
            while (System.currentTimeMillis() < until) {
                Packet p = read();
                if (p == null) break;
                if (p.cmd == A_WRTE && p.arg1 == local) {
                    send(A_OKAY, local, p.arg0, null);
                } else if (p.cmd == A_CLSE && p.arg1 == local) {
                    break;
                }
            }
            sock.setSoTimeout(old);
        } catch (Throwable ignored) {
        }
    }

    /** Servis acildiginda gelen OKAY'i bekler; cihaz tarafi id'yi dondurur. */
    private int waitRemote(int local, long deadline) {
        while (System.currentTimeMillis() < deadline) {
            Packet p = read();
            if (p == null) return -1;
            if (p.cmd == A_OKAY && p.arg1 == local) return p.arg0;
            if (p.cmd == A_CLSE && p.arg1 == local) return -1;
        }
        return -1;
    }

    // ---------- protokol ----------

    private void send(int cmd, int arg0, int arg1, byte[] data) throws Exception {
        int len = data == null ? 0 : data.length;
        // Bu ADB surumunde checksum alani yok sayilir; 0 gondermek yeterli.
        ByteBuffer bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(cmd);
        bb.putInt(arg0);
        bb.putInt(arg1);
        bb.putInt(len);
        bb.putInt(0);
        bb.putInt(cmd ^ 0xFFFFFFFF);
        out.write(bb.array());
        if (len > 0) out.write(data);
        out.flush();
    }

    private static final class Packet {
        int cmd, arg0, arg1;
        byte[] data;
    }

    // Kismi okumalari kaybetmemek icin kalici tamponlar. Boylece kisa okuma
    // zaman asimlari (or. drain) protokolu desenkronize etmez.
    private final byte[] hdrBuf = new byte[24];
    private int hdrFill = 0;
    private byte[] payloadBuf;
    private int payloadFill = 0;
    private int pendingCmd, pendingArg0, pendingArg1;

    private Packet read() {
        readTimedOut = false;
        try {
            if (payloadBuf == null) {
                while (hdrFill < 24) {
                    int r = in.read(hdrBuf, hdrFill, 24 - hdrFill);
                    if (r < 0) return null;
                    hdrFill += r;
                }
                ByteBuffer bb = ByteBuffer.wrap(hdrBuf, 0, 24).order(ByteOrder.LITTLE_ENDIAN);
                pendingCmd = bb.getInt();
                pendingArg0 = bb.getInt();
                pendingArg1 = bb.getInt();
                int len = bb.getInt();
                bb.getInt(); // crc
                bb.getInt(); // magic
                hdrFill = 0;
                if (len > 0) {
                    if (len > MAXDATA) return null; // bozuk akis
                    payloadBuf = new byte[len];
                    payloadFill = 0;
                } else {
                    Packet p = new Packet();
                    p.cmd = pendingCmd;
                    p.arg0 = pendingArg0;
                    p.arg1 = pendingArg1;
                    return p;
                }
            }
            while (payloadFill < payloadBuf.length) {
                int r = in.read(payloadBuf, payloadFill, payloadBuf.length - payloadFill);
                if (r < 0) return null;
                payloadFill += r;
            }
            Packet p = new Packet();
            p.cmd = pendingCmd;
            p.arg0 = pendingArg0;
            p.arg1 = pendingArg1;
            p.data = payloadBuf;
            payloadBuf = null;
            payloadFill = 0;
            return p;
        } catch (Throwable t) {
            readTimedOut = t instanceof java.net.SocketTimeoutException;
            return null;
        }
    }

    public synchronized void close() {
        try {
            if (sock != null) sock.close();
        } catch (Throwable ignored) {
        }
        sock = null;
        in = null;
        out = null;
        hdrFill = 0;
        payloadBuf = null;
        payloadFill = 0;
    }
}
