package io.burkay.kesif;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** ntfy.sh ile bildirim: mesaj (POST) ve fotograf eki (PUT). Hesap/token gerekmez. */
public final class Ntfy {

    /** Sabit varsayilanlar: arac uygulamasi ve cep PWA ayni degerleri kullanir. */
    public static final String DEFAULT_SERVER = "https://ntfy.sh";
    public static final String DEFAULT_TOPIC = "nobetci-brky-8k3v7q";

    private final String server;
    private final String topic;

    public Ntfy(String server, String topic) {
        this.server = norm(server);
        this.topic = topic == null ? "" : topic.trim();
    }

    private static String norm(String s) {
        if (s == null || s.trim().isEmpty()) return "https://ntfy.sh";
        String v = s.trim();
        if (!v.startsWith("http")) v = "https://" + v;
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    public boolean configured() {
        return !topic.isEmpty();
    }

    public String sendMessage(String title, String body, int priority) {
        if (!configured()) return "konu bos";
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/" + topic).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Title", enc(title));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "camera");
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes(StandardCharsets.UTF_8));
            os.close();
            String r = read(c);
            int code = c.getResponseCode();
            return (code >= 200 && code < 300 ? "ok(" + code + ") " : "HTTP " + code + " ") + r;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public String sendPhoto(File photo, String title, String caption, int priority) {
        if (!configured()) return "konu bos";
        if (photo == null || !photo.exists()) return "foto yok";
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/" + topic).openConnection();
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(40000);
            c.setRequestProperty("Filename", photo.getName());
            c.setRequestProperty("Title", enc(title));
            c.setRequestProperty("Message", enc(caption));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "camera");
            c.setRequestProperty("Content-Type", "image/jpeg");
            c.setFixedLengthStreamingMode((int) photo.length());
            OutputStream os = c.getOutputStream();
            FileInputStream fis = new FileInputStream(photo);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            fis.close();
            os.close();
            String r = read(c);
            int code = c.getResponseCode();
            return (code >= 200 && code < 300 ? "ok(" + code + ") " : "HTTP " + code + " ") + r;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String read(HttpURLConnection c) throws Exception {
        InputStream is;
        try {
            is = c.getInputStream();
        } catch (Throwable t) {
            is = c.getErrorStream();
        }
        if (is == null) return "";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = is.read(b)) > 0) bos.write(b, 0, n);
        String s = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    private String enc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toCharArray()) {
            if (ch > 127) sb.append(' ');
            else sb.append(ch);
        }
        return sb.toString();
    }

    /** Basit ham mesaj gonderir (DURUM gibi). Anahtar/deger JSON olabilir. */
    public static String sendRaw(String server, String topic, String title, String body) {
        if (topic == null || topic.trim().isEmpty()) return "konu bos";
        String srv = norm(server);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(srv + "/" + topic).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            if (title != null && !title.isEmpty()) c.setRequestProperty("Title", title);
            OutputStream os = c.getOutputStream();
            os.write(body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = c.getResponseCode();
            return code >= 200 && code < 300 ? "ok(" + code + ")" : "HTTP " + code;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Bir konudaki mesajlari ndjson olarak ceker. sinceSec = unix saniye. */
    public static String pollRaw(String server, String topic, long sinceSec) {
        if (topic == null || topic.trim().isEmpty()) return "";
        String srv = norm(server);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(srv + "/" + topic + "/json?poll=1&since=" + sinceSec).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            InputStream is = c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = is.read(b)) > 0) bos.write(b, 0, n);
            is.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Uzun omurlu SSE benzeri ndjson akisi. Her satiri satirTuketici'ye verir.
     *  Donus: 0=normal bitti, 429=hiz limiti, digerleri hata. */
    public static int stream(String server, String topic, long sinceSec, LineConsumer h) {
        if (topic == null || topic.trim().isEmpty()) return -1;
        String srv = norm(server);
        HttpURLConnection c = null;
        try {
            String url = srv + "/" + topic + "/json?since=" + sinceSec;
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(10000);
            c.setReadTimeout(0); // akis: sinirsiz
            c.setRequestProperty("Accept", "application/x-ndjson");
            int code = c.getResponseCode();
            if (code == 429) return 429;
            if (code != 200) return code;
            InputStream is = c.getInputStream();
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(is, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                try {
                    h.onLine(line);
                } catch (Throwable ignored) {
                }
            }
            return 0;
        } catch (Throwable t) {
            String m = String.valueOf(t);
            if (m.contains("429")) return 429;
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public interface LineConsumer {
        void onLine(String line);
    }
}
