package com.rajesh.docreader;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.HashMap;

/**
 * Tiny HTTP server so a phone browser on the same Wi-Fi can send documents to the glasses.
 * GET /            upload page
 * GET /list?pin=   JSON list of documents
 * POST /put?pin=&name=   raw file body
 * POST /del?pin=&name=   delete a document
 */
final class UploadServer {

    static final long MAX_UPLOAD = 60L * 1024 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final File dir;
    private final String pin;
    private final Runnable onChange;
    private volatile ServerSocket server;
    private volatile boolean running;
    private int port;

    UploadServer(File dir, String pin, Runnable onChange) {
        this.dir = dir; this.pin = pin; this.onChange = onChange;
    }

    int port() { return port; }
    boolean isRunning() { return running; }

    synchronized boolean start() {
        if (running) return true;
        for (int p = 8000; p <= 8005; p++) {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(p));
                server = s; port = p; running = true;
                break;
            } catch (Exception e) { /* try next port */ }
        }
        if (!running) return false;
        final ServerSocket s = server;
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        final Socket c = s.accept();
                        Thread h = new Thread(new Runnable() {
                            public void run() { handle(c); }
                        }, "upload-conn");
                        h.setDaemon(true);
                        h.start();
                    } catch (Exception e) {
                        if (!running) break;
                    }
                }
            }
        }, "upload-server");
        t.setDaemon(true);
        t.start();
        return true;
    }

    synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception e) { /* ignore */ }
        server = null;
    }

    static String safeName(String n) {
        if (n == null) return null;
        n = n.replace('\\', '/');
        int i = n.lastIndexOf('/');
        if (i >= 0) n = n.substring(i + 1);
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < n.length(); k++) {
            char c = n.charAt(k);
            if (c < 32 || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') continue;
            sb.append(c);
        }
        n = sb.toString().trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.length() == 0) return null;
        if (n.length() > 120) n = n.substring(n.length() - 120);
        return n;
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 8192) throw new Exception("header too long");
        }
        if (c < 0 && sb.length() == 0) return null;
        return sb.toString();
    }

    private void handle(Socket c) {
        try {
            c.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(c.getInputStream(), 65536);
            OutputStream out = c.getOutputStream();
            String req = readLine(in);
            if (req == null) return;
            String[] parts = req.split(" ");
            if (parts.length < 2) return;
            String method = parts[0], target = parts[1];
            long contentLength = -1;
            String line;
            while ((line = readLine(in)) != null && line.length() > 0) {
                int k = line.indexOf(':');
                if (k > 0 && line.substring(0, k).trim().equalsIgnoreCase("content-length")) {
                    try { contentLength = Long.parseLong(line.substring(k + 1).trim()); } catch (Exception e) { /* ignore */ }
                }
            }
            String path = target; String query = "";
            int q = target.indexOf('?');
            if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
            HashMap<String, String> params = new HashMap<String, String>();
            for (String kv : query.split("&")) {
                int e = kv.indexOf('=');
                if (e > 0) params.put(kv.substring(0, e), URLDecoder.decode(kv.substring(e + 1), "UTF-8"));
            }

            if (method.equals("GET") && path.equals("/")) {
                send(out, 200, "text/html; charset=utf-8", PAGE.getBytes(UTF8));
                return;
            }
            if (!pin.equals(params.get("pin"))) {
                send(out, 403, "text/plain; charset=utf-8", "Wrong PIN".getBytes(UTF8));
                return;
            }
            if (method.equals("GET") && path.equals("/list")) {
                send(out, 200, "application/json; charset=utf-8", listJson().getBytes(UTF8));
            } else if (method.equals("POST") && path.equals("/put")) {
                String name = safeName(params.get("name"));
                if (name == null || contentLength < 0) { send(out, 400, "text/plain", "Bad request".getBytes(UTF8)); return; }
                if (contentLength > MAX_UPLOAD) { send(out, 413, "text/plain", "File too large".getBytes(UTF8)); return; }
                dir.mkdirs();
                File tmp = new File(dir, ".upload-" + System.nanoTime() + ".part");
                long got = 0;
                FileOutputStream fo = new FileOutputStream(tmp);
                try {
                    byte[] b = new byte[65536];
                    while (got < contentLength) {
                        int n = in.read(b, 0, (int) Math.min(b.length, contentLength - got));
                        if (n < 0) break;
                        fo.write(b, 0, n);
                        got += n;
                    }
                } finally { fo.close(); }
                if (got != contentLength) { tmp.delete(); send(out, 400, "text/plain", "Upload interrupted".getBytes(UTF8)); return; }
                File dst = new File(dir, name);
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) { tmp.delete(); send(out, 500, "text/plain", "Could not save".getBytes(UTF8)); return; }
                send(out, 200, "text/plain; charset=utf-8", "OK".getBytes(UTF8));
                if (onChange != null) onChange.run();
            } else if (method.equals("POST") && path.equals("/del")) {
                String name = safeName(params.get("name"));
                boolean ok = name != null && new File(dir, name).delete();
                send(out, ok ? 200 : 404, "text/plain; charset=utf-8", (ok ? "OK" : "Not found").getBytes(UTF8));
                if (ok && onChange != null) onChange.run();
            } else {
                send(out, 404, "text/plain", "Not found".getBytes(UTF8));
            }
        } catch (Exception e) {
            /* drop connection */
        } finally {
            try { c.close(); } catch (Exception e) { /* ignore */ }
        }
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws Exception {
        String status = code == 200 ? "OK" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : code == 413 ? "Payload Too Large" : code == 500 ? "Server Error" : "Bad Request";
        String h = "HTTP/1.1 " + code + " " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(UTF8));
        out.write(body);
        out.flush();
    }

    static File[] docs(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return new File[0];
        java.util.ArrayList<File> l = new java.util.ArrayList<File>();
        for (File f : fs) if (f.isFile() && !f.getName().startsWith(".")) l.add(f);
        java.util.Collections.sort(l, new java.util.Comparator<File>() {
            public int compare(File a, File b) {
                long d = b.lastModified() - a.lastModified();
                return d > 0 ? 1 : d < 0 ? -1 : a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return l.toArray(new File[0]);
    }

    private String listJson() {
        StringBuilder sb = new StringBuilder("[");
        File[] fs = docs(dir);
        for (int i = 0; i < fs.length; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"name\":\"");
            String n = fs[i].getName();
            for (int k = 0; k < n.length(); k++) {
                char ch = n.charAt(k);
                if (ch == '"' || ch == '\\') sb.append('\\').append(ch);
                else if (ch < 32) sb.append(' ');
                else sb.append(ch);
            }
            sb.append("\",\"size\":").append(fs[i].length()).append('}');
        }
        return sb.append(']').toString();
    }

    private static final String PAGE = "<!doctype html><html><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Doc Reader upload</title>"
            + "<style>body{font-family:sans-serif;background:#0b0f0c;color:#d7ffd9;margin:0;padding:20px;max-width:560px}"
            + "h1{font-size:22px;margin:0 0 4px}p{color:#8fbf93;font-size:14px}"
            + "input[type=text]{font-size:20px;padding:10px;width:120px;border-radius:8px;border:1px solid #2e6b36;background:#101812;color:#d7ffd9}"
            + "button,.pick{display:inline-block;font-size:17px;padding:12px 18px;border-radius:10px;border:0;background:#2fd14a;color:#04130a;font-weight:600}"
            + ".row{display:flex;justify-content:space-between;align-items:center;gap:10px;padding:10px 0;border-bottom:1px solid #1d3a22;font-size:15px;word-break:break-all}"
            + ".del{background:#143019;color:#9be3a5;padding:8px 12px;font-size:14px}#st{min-height:22px;margin:14px 0;font-size:15px}"
            + "label{display:block;margin:16px 0 6px;font-size:14px;color:#8fbf93}</style></head><body>"
            + "<h1>Doc Reader</h1><p>Send TXT, PDF or Word (.docx) files to your glasses.</p>"
            + "<label>PIN shown on the glasses</label><input id=\"pin\" type=\"text\" inputmode=\"numeric\" maxlength=\"4\">"
            + "<label>Documents</label><input id=\"f\" type=\"file\" multiple accept=\".txt,.md,.pdf,.docx,text/plain,application/pdf\" style=\"display:none\">"
            + "<span class=\"pick\" id=\"pick\">Choose files</span><div id=\"st\"></div><div id=\"list\"></div>"
            + "<script>var pinEl=document.getElementById('pin'),st=document.getElementById('st'),fi=document.getElementById('f');"
            + "try{pinEl.value=sessionStorage.getItem('pin')||''}catch(e){}"
            + "function pin(){try{sessionStorage.setItem('pin',pinEl.value)}catch(e){}return encodeURIComponent(pinEl.value)}"
            + "function kb(n){return n<1024?n+' B':n<1048576?(n/1024).toFixed(0)+' KB':(n/1048576).toFixed(1)+' MB'}"
            + "function load(){if(pinEl.value.length<4)return;fetch('/list?pin='+pin()).then(function(r){if(r.status==403){st.textContent='Wrong PIN';return null}return r.json()}).then(function(l){if(!l)return;"
            + "var d=document.getElementById('list');d.innerHTML='';l.forEach(function(x){var r=document.createElement('div');r.className='row';"
            + "var s=document.createElement('span');s.textContent=x.name+' ('+kb(x.size)+')';var b=document.createElement('button');b.className='del';b.textContent='Delete';"
            + "b.onclick=function(){fetch('/del?pin='+pin()+'&name='+encodeURIComponent(x.name),{method:'POST'}).then(load)};r.appendChild(s);r.appendChild(b);d.appendChild(r)})}).catch(function(){})}"
            + "document.getElementById('pick').onclick=function(){if(pinEl.value.length<4){st.textContent='Enter the PIN first';return}fi.click()};"
            + "fi.onchange=function(){var fs=Array.prototype.slice.call(fi.files),i=0;function next(){if(i>=fs.length){st.textContent='Done. Open the document on your glasses.';fi.value='';load();return}"
            + "var f=fs[i++];st.textContent='Sending '+f.name+' ...';fetch('/put?pin='+pin()+'&name='+encodeURIComponent(f.name),{method:'POST',body:f}).then(function(r){"
            + "if(r.ok)next();else r.text().then(function(t){st.textContent=f.name+': '+t})}).catch(function(){st.textContent='Connection lost. Keep the glasses app open.'})}next()};"
            + "pinEl.oninput=load;load();</script></body></html>";
}
