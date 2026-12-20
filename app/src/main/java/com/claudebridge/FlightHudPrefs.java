package com.claudebridge;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/** Process-wide singletons + SharedPreferences-backed store. */
public final class FlightHudPrefs {
  private FlightHudPrefs() {}
  private static Core core;

  public static synchronized Core core(Context ctx) {
    if (core == null) {
      Prefs p = new Prefs(ctx.getApplicationContext());
      if (p.get("token") == null || p.get("token").isEmpty()) p.put("token", newToken());
      core = new Core(p);
    }
    return core;
  }

  public static String newToken() {
    byte[] b = new byte[12];
    new SecureRandom().nextBytes(b);
    StringBuilder sb = new StringBuilder();
    for (byte x : b) sb.append(String.format("%02x", x));
    return sb.toString();
  }

  public static final class Prefs implements Core.Store {
    private final SharedPreferences sp;
    public Prefs(Context ctx) { sp = ctx.getSharedPreferences("flighthud", Context.MODE_PRIVATE); }
    @Override public String get(String key) { return sp.getString(key, null); }
    @Override public void put(String key, String value) { sp.edit().putString(key, value).apply(); }
  }
}
