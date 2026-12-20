package com.flighthud.companion;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Minimal HTTP/1.1 server bound to 127.0.0.1 only — reachable by the Even app on this phone, nothing else. */
public final class LocalServer {
  public static final int PORT = 8788; // Claude Bridge itself uses 8787
  private final Core core;
  private final int port;
  private ServerSocket server;
  private final ExecutorService pool = Executors.newFixedThreadPool(4);
  private volatile boolean running;
  public volatile long requests = 0;
  public volatile long lastRequestAt = 0;

  public LocalServer(Core core, int port) { this.core = core; this.port = port; }

  public synchronized void start() throws Exception {
    if (running) return;
    server = new ServerSocket();
    server.setReuseAddress(true);
    server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
    running = true;
    Thread t = new Thread(() -> {
      while (running) {
        try { Socket s = server.accept(); pool.submit(() -> serve(s)); }
        catch (Exception e) { if (!running) break; }
      }
    }, "flighthud-server");
    t.setDaemon(true);
    t.start();
  }

  public synchronized void stop() {
    running = false;
    try { if (server != null) server.close(); } catch (Exception ignored) { }
    pool.shutdownNow();
  }

  public boolean isRunning() { return running; }

  private void serve(Socket s) {
    try (Socket sock = s) {
      sock.setSoTimeout(20000);
      InputStream in = new BufferedInputStream(sock.getInputStream());
      String requestLine = readLine(in);
      if (requestLine == null || requestLine.isEmpty()) return;
      String[] parts = requestLine.split(" ");
      if (parts.length < 2) return;
      String method = parts[0].toUpperCase(Locale.US);
      String target = parts[1];
      Map<String, String> headers = new HashMap<>();
      String line;
      while ((line = readLine(in)) != null && !line.isEmpty()) {
        int c = line.indexOf(':');
        if (c > 0) headers.put(line.substring(0, c).trim().toLowerCase(Locale.US), line.substring(c + 1).trim());
      }
      int len = 0;
      try { len = Integer.parseInt(headers.getOrDefault("content-length", "0")); } catch (Exception ignored) { }
      if (len > 1_000_000) len = 0;
      byte[] body = new byte[len];
      int read = 0;
      while (read < len) { int n = in.read(body, read, len - read); if (n < 0) break; read += n; }

      requests++; lastRequestAt = System.currentTimeMillis();
      OutputStream out = sock.getOutputStream();
      if (method.equals("OPTIONS")) { write(out, 204, ""); return; }

      String path = target, query = "";
      int qi = target.indexOf('?');
      if (qi >= 0) { path = target.substring(0, qi); query = target.substring(qi + 1); }
      Map<String, String> q = new HashMap<>();
      for (String kv : query.split("&")) {
        if (kv.isEmpty()) continue;
        int e = kv.indexOf('=');
        String k = e < 0 ? kv : kv.substring(0, e), v = e < 0 ? "" : kv.substring(e + 1);
        q.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
      }
      Core.Resp r = core.handle(method, path, q, new String(body, 0, read, StandardCharsets.UTF_8), headers.get("x-token"));
      write(out, r.status, r.body);
    } catch (Exception ignored) { }
  }

  private static String readLine(InputStream in) throws Exception {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    int c;
    while ((c = in.read()) >= 0) {
      if (c == '\n') break;
      if (c != '\r') b.write(c);
      if (b.size() > 16384) break;
    }
    if (c < 0 && b.size() == 0) return null;
    return b.toString("UTF-8");
  }

  private static void write(OutputStream out, int status, String body) throws Exception {
    byte[] b = body.getBytes(StandardCharsets.UTF_8);
    String reason = status == 200 ? "OK" : status == 204 ? "No Content" : status == 401 ? "Unauthorized" : status == 404 ? "Not Found" : status == 400 ? "Bad Request" : "Error";
    String h = "HTTP/1.1 " + status + " " + reason + "\r\n"
        + "Content-Type: application/json; charset=utf-8\r\n"
        + "Content-Length: " + b.length + "\r\n"
        + "Access-Control-Allow-Origin: *\r\n"
        + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
        + "Access-Control-Allow-Headers: Content-Type, X-Token\r\n"
        + "Access-Control-Allow-Private-Network: true\r\n"
        + "Access-Control-Max-Age: 86400\r\n"
        + "Cache-Control: no-store\r\n"
        + "Connection: close\r\n\r\n";
    out.write(h.getBytes(StandardCharsets.US_ASCII));
    out.write(b);
    out.flush();
  }
}
