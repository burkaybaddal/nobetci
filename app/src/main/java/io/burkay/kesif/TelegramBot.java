package io.burkay.kesif;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Minimal Telegram Bot API istemcisi (sendMessage / sendPhoto). */
public final class TelegramBot {

    private final String token;
    private final String chatId;

    public TelegramBot(String token, String chatId) {
        this.token = token == null ? "" : token.trim();
        this.chatId = chatId == null ? "" : chatId.trim();
    }

    public boolean configured() {
        return !token.isEmpty() && !chatId.isEmpty();
    }

    public String sendMessage(String text) {
        if (!configured()) return "ayar yok";
        try {
            String url = "https://api.telegram.org/bot" + token + "/sendMessage";
            String body = "chat_id=" + enc(chatId) + "&text=" + enc(text)
                    + "&disable_web_page_preview=true";
            return post(url, body.getBytes(StandardCharsets.UTF_8),
                    "application/x-www-form-urlencoded", null, null);
        } catch (Throwable t) {
            return "hata: " + t;
        }
    }

    public String sendPhoto(File photo, String caption) {
        if (!configured()) return "ayar yok";
        if (photo == null || !photo.exists()) return "foto yok";
        HttpURLConnection conn = null;
        try {
            String boundary = "----BurkayBoundary" + System.currentTimeMillis();
            String url = "https://api.telegram.org/bot" + token + "/sendPhoto";
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setDoOutput(true);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

            OutputStream raw = conn.getOutputStream();
            DataOutputStream out = new DataOutputStream(raw);

            writeField(out, boundary, "chat_id", chatId);
            if (caption != null && !caption.isEmpty()) {
                writeField(out, boundary, "caption", caption);
            }

            out.writeBytes("--" + boundary + "\r\n");
            out.writeBytes("Content-Disposition: form-data; name=\"photo\"; filename=\""
                    + photo.getName() + "\"\r\n");
            out.writeBytes("Content-Type: image/jpeg\r\n\r\n");
            FileInputStream fis = new FileInputStream(photo);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
            fis.close();
            out.writeBytes("\r\n--" + boundary + "--\r\n");
            out.flush();
            out.close();

            return readResponse(conn);
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void writeField(DataOutputStream out, String boundary, String name, String value)
            throws Exception {
        out.writeBytes("--" + boundary + "\r\n");
        out.writeBytes("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n");
        out.write(value.getBytes(StandardCharsets.UTF_8));
        out.writeBytes("\r\n");
    }

    private String post(String url, byte[] body, String type, String extraHeader, String extraVal)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setDoOutput(true);
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Content-Type", type);
        if (extraHeader != null) conn.setRequestProperty(extraHeader, extraVal);
        OutputStream os = conn.getOutputStream();
        os.write(body);
        os.close();
        String r = readResponse(conn);
        conn.disconnect();
        return r;
    }

    private String readResponse(HttpURLConnection conn) throws Exception {
        InputStream is;
        try {
            is = conn.getInputStream();
        } catch (Throwable t) {
            is = conn.getErrorStream();
        }
        if (is == null) return "bos yanit";
        byte[] all = readAll(is);
        return new String(all, StandardCharsets.UTF_8);
    }

    private byte[] readAll(InputStream is) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private String enc(String s) throws Exception {
        return java.net.URLEncoder.encode(s, "UTF-8");
    }
}
