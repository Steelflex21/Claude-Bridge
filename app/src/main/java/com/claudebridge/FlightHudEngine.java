package com.claudebridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * Drop-in engine: start it from any existing foreground service (e.g. Claude Bridge's)
 * to run the Flight HUD local server + background flight alerts. No service of its own.
 *
 *   FlightHudEngine.get(ctx).start();   // in your service's onCreate / onStartCommand
 *   FlightHudEngine.get(ctx).stop();    // in onDestroy
 */
public final class FlightHudEngine {
  static final String CH_ALERTS = "flighthud_alerts";
  private static FlightHudEngine inst;
  public static synchronized FlightHudEngine get(Context ctx) { if (inst == null) inst = new FlightHudEngine(ctx.getApplicationContext()); return inst; }

  private final Context ctx;
  private final Core core;
  private LocalServer server;
  private Thread monitor;
  private volatile boolean monitoring;
  public volatile String lastAlert;
  /** Activity to open when an alert is tapped, and the small icon to use (set by the host app). */
  public Class<?> openActivity;
  public int smallIcon = android.R.drawable.ic_dialog_alert;

  private FlightHudEngine(Context ctx) { this.ctx = ctx; this.core = FlightHudPrefs.core(ctx); }

  public Core core() { return core; }
  public boolean isRunning() { return server != null && server.isRunning(); }
  public boolean isEnabled() { return !"0".equals(core.store.get("enabled")); }
  public void setEnabled(boolean on) { core.store.put("enabled", on ? "1" : "0"); if (on) start(); else stop(); }

  public synchronized void start() {
    if (!isEnabled()) return;
    NotificationChannel al = new NotificationChannel(CH_ALERTS, "Flight alerts", NotificationManager.IMPORTANCE_HIGH);
    al.setDescription("Gate changes, delays, boarding, time to leave");
    ctx.getSystemService(NotificationManager.class).createNotificationChannel(al);
    if (server == null || !server.isRunning()) {
      try { server = new LocalServer(core, LocalServer.PORT); server.start(); }
      catch (Exception e) { core.lastError = "Port " + LocalServer.PORT + " busy: " + e.getMessage(); }
    }
    if (monitor == null) {
      monitoring = true;
      monitor = new Thread(() -> {
        while (monitoring) {
          long sleep = 60000;
          try {
            Logic.Alert a = core.nextAlert();
            if (a != null) postAlert(a.title, a.text, a.id);
            sleep = core.monitorIntervalMs();
          } catch (Throwable t) { core.lastError = String.valueOf(t.getMessage()); }
          try { Thread.sleep(sleep); } catch (InterruptedException e) { break; }
        }
      }, "flighthud-monitor");
      monitor.setDaemon(true);
      monitor.start();
    }
  }

  public synchronized void stop() {
    monitoring = false;
    if (monitor != null) monitor.interrupt();
    monitor = null;
    if (server != null) server.stop();
    server = null;
  }

  public void postAlert(String title, String text, String id) {
    lastAlert = title + " — " + text;
    Notification.Builder b = new Notification.Builder(ctx, CH_ALERTS)
        .setSmallIcon(smallIcon)
        .setContentTitle(title).setContentText(text)
        .setStyle(new Notification.BigTextStyle().bigText(text))
        .setCategory(Notification.CATEGORY_REMINDER).setAutoCancel(true);
    if (openActivity != null) {
      Intent i = new Intent(ctx, openActivity).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("tab", "flighthud");
      b.setContentIntent(PendingIntent.getActivity(ctx, 77, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
    }
    ctx.getSystemService(NotificationManager.class).notify(200000 + Math.abs(id.hashCode() % 100000), b.build());
  }
}
