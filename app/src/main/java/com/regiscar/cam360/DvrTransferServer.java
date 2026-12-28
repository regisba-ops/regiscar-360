package com.regiscar.cam360;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Embedded HTTP streaming & download server (port 8766) allowing a smartphone on the same Wi-Fi/Hotspot
 * to scan a QR Code and browse, stream (HTTP 206 Range), or download 360 DVR videos & snapshots directly.
 */
public class DvrTransferServer {
    public static final int PORT = 8766;

    public interface DataDelegate {
        DvrScanner.ScanResult getCurrentScan();
    }

    private final DataDelegate delegate;
    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private String sessionPin;
    private int downloadCount = 0;

    public DvrTransferServer(DataDelegate delegate) {
        this.delegate = delegate;
        regeneratePin();
    }

    public void regeneratePin() {
        this.sessionPin = String.valueOf(1000 + new Random().nextInt(9000));
    }

    public String getSessionPin() { return sessionPin; }
    public boolean isRunning() { return running; }
    public int getDownloadCount() { return downloadCount; }

    public String getAccessUrl() {
        return "http://" + getLocalIpAddress() + ":" + PORT + "/?t=" + sessionPin;
    }

    public synchronized boolean start() {
        if (running) return true;
        try {
            serverSocket = new ServerSocket(PORT);
            serverSocket.setReuseAddress(true);
            running = true;
            new Thread(new Runnable() {
                @Override public void run() {
                    while (running) {
                        try {
                            final Socket client = serverSocket.accept();
                            new Thread(new Runnable() {
                                @Override public void run() { handleClient(client); }
                            }).start();
                        } catch (Exception e) {
                            if (!running) break;
                        }
                    }
                }
            }, "RegisCar360-TransferServer").start();
            return true;
        } catch (Exception e) {
            running = false;
            return false;
        }
    }

    public synchronized void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        serverSocket = null;
    }

    private void handleClient(Socket sock) {
        try {
            sock.setSoTimeout(15000);
            BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            String reqLine = br.readLine();
            if (reqLine == null || reqLine.isEmpty()) { sock.close(); return; }

            String rangeHeader = null;
            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.US).startsWith("range:")) {
                    rangeHeader = line.substring(6).trim();
                }
            }

            String[] parts = reqLine.split(" ");
            String fullPath = parts.length >= 2 ? parts[1] : "/";
            String path = fullPath;
            Map<String, String> query = new HashMap<String, String>();
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                parseQuery(fullPath.substring(qIdx + 1), query);
            }

            OutputStream out = sock.getOutputStream();
            boolean authed = sessionPin.equals(query.get("t"));

            if ("/".equals(path) || "/index.html".equals(path)) {
                if (!authed) {
                    sendText(out, 403, "text/html; charset=UTF-8",
                            "<html><body style='background:#0A0E14;color:#fff;font-family:sans-serif;text-align:center;padding:40px'><h2>RegisCar 360 DVR</h2><p>Escaneie o QR Code na tela da central para acessar os vídeos e fotos.</p></body></html>");
                } else {
                    sendText(out, 200, "text/html; charset=UTF-8", buildMobileHtml(sessionPin));
                }
            } else if ("/api/list".equals(path)) {
                if (!authed) {
                    sendText(out, 403, "application/json", "{\"ok\":false}");
                } else {
                    sendText(out, 200, "application/json; charset=UTF-8", buildListJson());
                }
            } else if ("/file".equals(path)) {
                if (!authed) {
                    sendText(out, 403, "text/plain", "Unauthorized");
                } else {
                    String id = query.get("id");
                    boolean download = "1".equals(query.get("dl"));
                    DvrScanner.MediaEntry entry = findById(id);
                    if (entry == null || !entry.file.exists()) {
                        sendText(out, 404, "text/plain", "File not found");
                    } else {
                        if (download) downloadCount++;
                        streamFile(out, entry.file, download, rangeHeader);
                    }
                }
            } else {
                sendText(out, 404, "text/plain", "Not Found");
            }
        } catch (Exception ignored) {
        } finally {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private DvrScanner.MediaEntry findById(String id) {
        if (id == null || delegate == null) return null;
        DvrScanner.ScanResult scan = delegate.getCurrentScan();
        if (scan == null) return null;
        for (DvrScanner.MediaEntry e : scan.videos) if (id.equals(e.id)) return e;
        for (DvrScanner.MediaEntry e : scan.photos) if (id.equals(e.id)) return e;
        return null;
    }

    private String buildListJson() {
        JSONObject root = new JSONObject();
        try {
            DvrScanner.ScanResult scan = delegate != null ? delegate.getCurrentScan() : new DvrScanner.ScanResult();
            JSONArray vids = new JSONArray();
            for (DvrScanner.MediaEntry v : scan.videos) {
                JSONObject o = new JSONObject();
                o.put("id", v.id);
                o.put("name", v.name);
                o.put("date", v.dateFolder);
                o.put("time", v.timeLabel);
                o.put("size", v.getSizeDisplay());
                o.put("prot", v.isProtected);
                o.put("src", v.sourceTag);
                vids.put(o);
            }
            JSONArray pics = new JSONArray();
            for (DvrScanner.MediaEntry p : scan.photos) {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("date", p.dateFolder);
                o.put("time", p.timeLabel);
                o.put("size", p.getSizeDisplay());
                o.put("prot", p.isProtected);
                pics.put(o);
            }
            root.put("videos", vids);
            root.put("photos", pics);
        } catch (Exception ignored) {}
        return root.toString();
    }

    private void streamFile(OutputStream out, File f, boolean forceDownload, String rangeHeader) throws Exception {
        long fileLen = f.length();
        long start = 0;
        long end = fileLen - 1;
        boolean partial = false;

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            String spec = rangeHeader.substring(6).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String s1 = spec.substring(0, dash).trim();
                    String s2 = spec.substring(dash + 1).trim();
                    if (!s1.isEmpty()) start = Long.parseLong(s1);
                    if (!s2.isEmpty()) end = Long.parseLong(s2);
                    if (end >= fileLen) end = fileLen - 1;
                    if (start <= end && start >= 0) partial = true;
                } catch (Exception ignored) {}
            }
        }

        long contentLen = end - start + 1;
        String mime = guessMime(f.getName());
        StringBuilder hdr = new StringBuilder();
        hdr.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        hdr.append("Content-Type: ").append(mime).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        hdr.append("Content-Length: ").append(contentLen).append("\r\n");
        if (partial) {
            hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(fileLen).append("\r\n");
        }
        if (forceDownload) {
            hdr.append("Content-Disposition: attachment; filename=\"").append(f.getName()).append("\"\r\n");
        }
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));

        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            raf.seek(start);
            byte[] buf = new byte[65536];
            long left = contentLen;
            while (left > 0) {
                int r = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (r <= 0) break;
                out.write(buf, 0, r);
                left -= r;
            }
            out.flush();
        } finally {
            try { raf.close(); } catch (Exception ignored) {}
        }
    }

    private String guessMime(String name) {
        String low = name.toLowerCase(Locale.US);
        if (low.endsWith(".mp4")) return "video/mp4";
        if (low.endsWith(".ts")) return "video/mp2t";
        if (low.endsWith(".jpg") || low.endsWith(".jpeg")) return "image/jpeg";
        if (low.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    private void sendText(OutputStream out, int code, String contentType, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String status = (code == 200) ? "200 OK" : (code == 403 ? "403 Forbidden" : "404 Not Found");
        String header = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void parseQuery(String qs, Map<String, String> out) {
        if (qs == null || qs.isEmpty()) return;
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            try {
                if (eq > 0) {
                    out.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
                            URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                }
            } catch (Exception ignored) {}
        }
    }

    public static String getLocalIpAddress() {
        String fallback = "127.0.0.1";
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName().toLowerCase(Locale.US);
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")) return ip;
                        fallback = ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private String buildMobileHtml(String pin) {
        return "<!DOCTYPE html><html lang='pt-BR'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>RegisCar 360 — DVR no Celular</title>"
                + "<style>"
                + "*{box-sizing:border-box;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;}"
                + "body{margin:0;background:#0A0E14;color:#fff;padding:14px;padding-bottom:32px;}"
                + ".top{display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;}"
                + ".brand{color:#00D4FF;font-weight:800;font-size:18px;}"
                + ".pill{background:#131A24;border:1px solid #223044;color:#2EE59D;padding:5px 10px;border-radius:14px;font-size:11px;font-weight:700;}"
                + ".tabs{display:flex;gap:8px;margin-bottom:12px;}"
                + ".tabs button{flex:1;background:#131A24;color:#9BAAC0;border:1px solid #223044;border-radius:12px;padding:11px 6px;font-weight:700;font-size:13px;}"
                + ".tabs button.active{background:#0E2D3D;border-color:#00D4FF;color:#00D4FF;}"
                + ".item{background:#131A24;border:1px solid #223044;border-radius:14px;padding:12px;margin-bottom:8px;display:flex;justify-content:space-between;align-items:center;gap:10px;}"
                + ".meta{min-width:0;flex:1;}"
                + ".t1{font-weight:700;font-size:14px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}"
                + ".t2{font-size:12px;color:#8B9BB4;margin-top:2px;}"
                + ".star{color:#FF9500;font-weight:800;}"
                + "a.btn{background:#00D4FF;color:#0A0E14;text-decoration:none;font-weight:800;font-size:12px;padding:9px 12px;border-radius:10px;white-space:nowrap;}"
                + "a.btn2{background:#1B2433;color:#fff;border:1px solid #2A3B52;}"
                + ".grid{display:grid;grid-template-columns:repeat(2,1fr);gap:8px;}"
                + ".pcard{background:#131A24;border:1px solid #223044;border-radius:12px;padding:8px;text-align:center;}"
                + ".pcard img{width:100%;height:110px;object-fit:cover;border-radius:8px;margin-bottom:6px;}"
                + "select{width:100%;background:#131A24;color:#fff;border:1px solid #223044;border-radius:10px;padding:10px;font-size:14px;margin-bottom:10px;}"
                + "</style></head><body>"
                + "<div class='top'><div class='brand'>REGISCAR 360 DVR</div><div class='pill' id='cnt'>Conectado</div></div>"
                + "<div class='tabs'>"
                + "<button id='tb_vid' class='active' onclick=\"setTab('vid')\">🎬 Vídeos DVR</button>"
                + "<button id='tb_ev' onclick=\"setTab('ev')\">⭐ Evidências</button>"
                + "<button id='tb_pic' onclick=\"setTab('pic')\">📷 Fotos</button>"
                + "</div>"
                + "<select id='dateSel' onchange='render()'></select>"
                + "<div id='box'>Carregando gravações da central...</div>"
                + "<script>"
                + "var T='" + pin + "', DATA={videos:[],photos:[]}, TAB='vid';"
                + "function setTab(t){TAB=t;['vid','ev','pic'].forEach(function(k){document.getElementById('tb_'+k).className=(k===t?'active':'');});"
                + "document.getElementById('dateSel').style.display=(t==='vid'?'block':'none');render();}"
                + "function render(){var box=document.getElementById('box');box.innerHTML='';"
                + "if(TAB==='pic'){var g=document.createElement('div');g.className='grid';"
                + "if(!DATA.photos.length){box.innerHTML='<p style=\"color:#8B9BB4\">Nenhuma foto encontrada.</p>';return;}"
                + "DATA.photos.forEach(function(p){var d=document.createElement('div');d.className='pcard';"
                + "d.innerHTML='<img src=\"/file?t='+T+'&id='+p.id+'\"><div class=\"t2\">'+p.date+' '+p.time+'</div><br><a class=\"btn\" href=\"/file?t='+T+'&id='+p.id+'&dl=1\">Baixar Foto</a>';g.appendChild(d);});"
                + "box.appendChild(g);return;}"
                + "var selD=document.getElementById('dateSel').value;"
                + "var list=DATA.videos.filter(function(v){return TAB==='ev'?v.prot:(!selD||v.date===selD);});"
                + "if(!list.length){box.innerHTML='<p style=\"color:#8B9BB4\">Nenhum vídeo nesta categoria.</p>';return;}"
                + "list.forEach(function(v){var row=document.createElement('div');row.className='item';"
                + "row.innerHTML='<div class=\"meta\"><div class=\"t1\">'+(v.prot?'<span class=\"star\">★ </span>':'')+v.date+' • '+v.time+'</div>'"
                + "+'<div class=\"t2\">'+v.name+' • '+v.size+' • '+v.src+'</div></div>'"
                + "+'<a class=\"btn\" href=\"/file?t='+T+'&id='+v.id+'&dl=1\">⬇ Baixar</a>';box.appendChild(row);});}"
                + "fetch('/api/list?t='+T).then(function(r){return r.json();}).then(function(d){DATA=d;"
                + "document.getElementById('cnt').textContent=d.videos.length+' vídeos • '+d.photos.length+' fotos';"
                + "var dates=[],seen={};d.videos.forEach(function(v){if(!seen[v.date]){seen[v.date]=1;dates.push(v.date);}});"
                + "var sel=document.getElementById('dateSel');sel.innerHTML='<option value=\"\">Todas as datas ('+d.videos.length+')</option>';"
                + "dates.forEach(function(dt){var o=document.createElement('option');o.value=dt;o.textContent='Data: '+dt;sel.appendChild(o);});"
                + "if(dates.length)sel.value=dates[0];render();});"
                + "</script></body></html>";
    }
}
