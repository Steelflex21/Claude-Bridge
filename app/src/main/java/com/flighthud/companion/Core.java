package com.flighthud.companion;

import com.flighthud.companion.Json.JArr;
import com.flighthud.companion.Json.JObj;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Everything the Cloudflare worker used to do, running on the phone:
 * flight status (AeroDataBox), transit (Transitland), weather (Open-Meteo),
 * drive time (OSRM), caching, and alert decisions.
 */
public final class Core {
  public interface Store {
    String get(String key);
    void put(String key, String value);
  }

  /** Upstream base URLs — overridable for tests. */
  public String adbBase = "https://aerodatabox.p.rapidapi.com";
  public String adbHost = "aerodatabox.p.rapidapi.com";
  public String transitBase = "https://transit.land/api/v2/rest";
  public String meteoBase = "https://api.open-meteo.com";
  public String osrmBase = "https://router.project-osrm.org";

  public final Store store;
  static final double MIN = 60000;
  private final Map<String, Object[]> mem = new ConcurrentHashMap<>(); // key -> {expMs, value}
  private final Map<String, Long> lastForced = new ConcurrentHashMap<>();
  private final ExecutorService pool = Executors.newFixedThreadPool(6);
  public volatile long apiCalls = 0;
  public volatile String lastError = null;

  public Core(Store store) { this.store = store; }

  String adbKey() { return nz(store.get("adbKey")); }
  String transitKey() { return nz(store.get("transitKey")); }
  public String token() { return nz(store.get("token")); }
  static String nz(String s) { return s == null ? "" : s.trim(); }

  // ---------------- HTTP ----------------
  public static final class Resp {
    public final int status; public final String body;
    Resp(int status, String body) { this.status = status; this.body = body; }
  }

  Object getJson(String url, Map<String, String> headers) throws Exception {
    apiCalls++;
    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
    c.setConnectTimeout(10000); c.setReadTimeout(15000);
    c.setRequestProperty("Accept", "application/json");
    c.setRequestProperty("User-Agent", "FlightHUD-Companion/1.0");
    if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
    int code = c.getResponseCode();
    if (code == 204) return null;
    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
    String body = in == null ? "" : readAll(in);
    c.disconnect();
    if (code >= 400) throw new Exception(new URL(url).getHost() + " " + code);
    return Json.parse(body);
  }

  static String readAll(InputStream in) throws Exception {
    ByteArrayOutputStream bo = new ByteArrayOutputStream();
    byte[] b = new byte[8192]; int n;
    while ((n = in.read(b)) > 0) bo.write(b, 0, n);
    in.close();
    return bo.toString("UTF-8");
  }

  static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; } }

  // ---------------- caching ----------------
  interface Loader { Object load() throws Exception; }
  interface Ttl { double of(Object v); }

  Object cached(String key, Ttl ttl, Loader fn, boolean persist, boolean force) throws Exception {
    long now = System.currentTimeMillis();
    Object[] m = mem.get(key);
    if (!force && m != null && (Long) m[0] > now) return m[1];
    if (!force && persist) {
      JObj p = Json.parseObj(store.get("c:" + key));
      if (p.containsKey("exp") && p.num("exp") > now) { mem.put(key, new Object[]{(long) p.num("exp"), p.get("val")}); return p.get("val"); }
    }
    Object val = fn.load();
    long exp = now + (long) ttl.of(val);
    mem.put(key, new Object[]{exp, val});
    if (persist) store.put("c:" + key, Json.stringify(new JObj().put2("exp", (double) exp).put2("val", val)));
    return val;
  }

  // ---------------- flights ----------------
  public static String normNum(String raw) { return raw == null ? "" : raw.toUpperCase(Locale.US).replaceAll("[^A-Z0-9]", ""); }
  static String fixTime(JObj o) { return o == null || o.str("utc") == null ? null : Logic.toIso(Logic.parseIso(o.str("utc"))); }

  static JObj normPoint(JObj m) {
    if (m == null) m = new JObj();
    JObj a = m.objOrEmpty("airport"), loc = a.objOrEmpty("location");
    return new JObj()
        .put2("iata", a.str("iata") != null ? a.str("iata") : a.str("icao")).put2("icao", a.str("icao"))
        .put2("name", a.str("shortName") != null ? a.str("shortName") : a.str("name")).put2("city", a.str("municipalityName"))
        .put2("tz", a.str("timeZone")).put2("lat", loc.get("lat")).put2("lon", loc.get("lon")).put2("country", a.str("countryCode"))
        .put2("terminal", m.str("terminal")).put2("gate", m.str("gate")).put2("checkIn", m.str("checkInDesk")).put2("baggage", m.str("baggageBelt"));
  }

  static JObj normLeg(JObj f) {
    JObj d = f.objOrEmpty("departure"), a = f.objOrEmpty("arrival");
    String sl = d.objOrEmpty("scheduledTime").str("local");
    JObj leg = new JObj()
        .put2("num", normNum(f.str("number"))).put2("airline", f.objOrEmpty("airline").str("name")).put2("callSign", f.str("callSign"))
        .put2("date", sl != null && sl.length() >= 10 ? sl.substring(0, 10) : null)
        .put2("from", normPoint(d)).put2("to", normPoint(a))
        .put2("schedDep", fixTime(d.obj("scheduledTime")))
        .put2("estDep", fixTime(d.obj("revisedTime") != null ? d.obj("revisedTime") : d.obj("predictedTime")))
        .put2("actualDep", fixTime(d.obj("runwayTime")))
        .put2("schedArr", fixTime(a.obj("scheduledTime")))
        .put2("estArr", fixTime(a.obj("revisedTime") != null ? a.obj("revisedTime") : a.obj("predictedTime")))
        .put2("actualArr", fixTime(a.obj("runwayTime")))
        .put2("status", f.str("status") != null ? f.str("status") : "Unknown")
        .put2("aircraft", f.objOrEmpty("aircraft").str("model")).put2("reg", f.objOrEmpty("aircraft").str("reg"))
        .put2("codeshare", f.str("codeshareStatus")).put2("updated", f.str("lastUpdatedUtc"));
    double now = System.currentTimeMillis();
    if (Logic.parseIso(leg.str("actualDep")) > now) leg.put("actualDep", null);
    if (Logic.parseIso(leg.str("actualArr")) > now) leg.put("actualArr", null);
    return leg;
  }

  /** Fresh often near departure, rarely otherwise — protects your AeroDataBox quota. */
  static double flightTtl(JArr legs) {
    double now = System.currentTimeMillis();
    if (legs == null || legs.isEmpty()) return 30 * MIN;
    double best = 360 * MIN;
    for (int i = 0; i < legs.size(); i++) {
      JObj l = legs.obj(i);
      double dep = Logic.depTime(l), arr = Logic.arrTime(l);
      double toDep = (dep - now) / MIN; double ttl;
      String st = l.str("status");
      if (("Canceled".equals(st) || "Arrived".equals(st)) && (now - arr) / MIN > 30) ttl = 360;
      else if (toDep > 1440) ttl = 180;
      else if (toDep > 360) ttl = 60;
      else if (toDep > 120) ttl = 20;
      else if (now < arr + 45 * MIN) ttl = 5;
      else ttl = 60;
      best = Math.min(best, ttl * MIN);
    }
    return best;
  }

  public JObj fetchFlight(String num, String date, boolean force) throws Exception {
    String n = normNum(num);
    if (!n.matches("^[A-Z0-9]{2,3}\\d{1,4}[A-Z]?$")) throw new Exception("Flight number looks wrong (e.g. DL1234)");
    if (adbKey().isEmpty()) throw new Exception("Add your AeroDataBox key in the companion app");
    String key = "f:" + n + ":" + (date == null || date.isEmpty() ? "next" : date);
    Long lf = lastForced.get(key);
    if (force && lf != null && System.currentTimeMillis() - lf < 2 * MIN) force = false; // forced refresh at most every 2 min
    if (force) lastForced.put(key, System.currentTimeMillis());
    final String path = (date == null || date.isEmpty()) ? "/flights/number/" + n : "/flights/number/" + n + "/" + date;
    return (JObj) cached(key, v -> flightTtl(((JObj) v).arr("legs")), () -> {
      Map<String, String> h = new LinkedHashMap<>();
      h.put("X-RapidAPI-Key", adbKey()); h.put("X-RapidAPI-Host", adbHost);
      Object raw = getJson(adbBase + path + "?withAircraftImage=false&withLocation=false&dateLocalRole=Departure", h);
      JArr legs = new JArr(); Set<String> seen = new HashSet<>();
      if (raw instanceof JArr) for (Object o : (JArr) raw) {
        if (!(o instanceof JObj) || ((JObj) o).bool("isCargo")) continue;
        JObj l = normLeg((JObj) o);
        String k = l.objOrEmpty("from").str("iata") + "-" + l.objOrEmpty("to").str("iata") + "-" + l.str("schedDep");
        if (seen.add(k)) legs.add(l);
      }
      legs.sort((x, y) -> Double.compare(Logic.parseIso(((JObj) x).str("schedDep")), Logic.parseIso(((JObj) y).str("schedDep"))));
      return new JObj().put2("legs", legs).put2("fetchedAt", (double) System.currentTimeMillis());
    }, true, force);
  }

  JArr liveLegs(JObj trip, boolean force) {
    JArr out = new JArr();
    for (Object o : trip.arrOrEmpty("legs")) {
      JObj cfg = (JObj) o;
      try {
        JObj r = fetchFlight(cfg.str("num"), cfg.str("date"), force);
        JObj pick = null;
        for (Object lo : r.arrOrEmpty("legs")) { JObj l = (JObj) lo; if (cfg.str("from") == null || cfg.str("from").equals(l.objOrEmpty("from").str("iata"))) { pick = l; break; } }
        if (pick == null && !r.arrOrEmpty("legs").isEmpty()) pick = r.arrOrEmpty("legs").obj(0);
        if (pick != null) { JObj l = pick.copy(); l.put("fetchedAt", r.get("fetchedAt")); l.put("seat", cfg.str("seat")); l.put("conf", cfg.str("conf")); out.add(l); }
        else out.add(errLeg(cfg, "not found"));
      } catch (Exception e) { out.add(errLeg(cfg, e.getMessage())); lastError = e.getMessage(); }
    }
    if (out.size() > 1) out.removeIf(x -> ((JObj) x).containsKey("error"));
    return out;
  }
  static JObj errLeg(JObj cfg, String err) { return new JObj().put2("num", normNum(cfg.str("num"))).put2("date", cfg.str("date")).put2("error", err).put2("from", new JObj()).put2("to", new JObj()); }

  JObj airportDelays(String icao) {
    if (icao == null || adbKey().isEmpty()) return null;
    try {
      return (JObj) cached("d:" + icao, v -> 30 * MIN, () -> {
        Map<String, String> h = new LinkedHashMap<>(); h.put("X-RapidAPI-Key", adbKey()); h.put("X-RapidAPI-Host", adbHost);
        Object raw = getJson(adbBase + "/airports/icao/" + icao + "/delays", h);
        JObj r = raw instanceof JArr && !((JArr) raw).isEmpty() ? ((JArr) raw).obj(((JArr) raw).size() - 1) : (raw instanceof JObj ? (JObj) raw : new JObj());
        JObj dep = r.objOrEmpty("departuresDelayInformation");
        return new JObj().put2("medianDelayMin", spanToMin(dep.str("medianDelay"))).put2("delayIndex", dep.get("delayIndex"))
            .put2("cancelled", dep.get("numCancelled")).put2("total", dep.get("numTotal"));
      }, true, false);
    } catch (Exception e) { return null; }
  }
  static Double spanToMin(String s) {
    if (s == null) return null;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(-)?(?:(\\d+)\\.)?(\\d+):(\\d+)").matcher(s);
    if (!m.find()) return null;
    double v = (m.group(2) != null ? Integer.parseInt(m.group(2)) * 1440 : 0) + Integer.parseInt(m.group(3)) * 60 + Integer.parseInt(m.group(4));
    return m.group(1) != null ? -v : v;
  }

  // ---------------- weather + drive ----------------
  static final Map<Integer, String> WMO = new LinkedHashMap<>();
  static {
    int[] k = {0, 1, 2, 3, 45, 48, 51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99};
    String[] v = {"Clear", "Mostly clear", "Partly cloudy", "Overcast", "Fog", "Fog", "Drizzle", "Drizzle", "Drizzle", "Frz drizzle", "Frz drizzle", "Light rain", "Rain", "Heavy rain", "Frz rain", "Frz rain", "Light snow", "Snow", "Heavy snow", "Snow", "Showers", "Showers", "Heavy showers", "Snow showers", "Snow showers", "T-storms", "T-storms", "T-storms"};
    for (int i = 0; i < k.length; i++) WMO.put(k[i], v[i]);
  }

  JObj weather(Object latO, Object lonO, String units) {
    if (!(latO instanceof Number) || !(lonO instanceof Number)) return null;
    double lat = ((Number) latO).doubleValue(), lon = ((Number) lonO).doubleValue();
    String u = "C".equals(units) ? "celsius" : "fahrenheit";
    try {
      return (JObj) cached(String.format(Locale.US, "w:%.2f,%.2f:%s", lat, lon, u), v -> 30 * MIN, () -> {
        JObj r = (JObj) getJson(String.format(Locale.US, "%s/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&temperature_unit=%s&wind_speed_unit=mph&timezone=auto", meteoBase, lat, lon, u), null);
        JObj cur = r.objOrEmpty("current"), day = r.objOrEmpty("daily");
        String text = WMO.get((int) cur.num("weather_code"));
        return new JObj().put2("temp", (double) Math.round(cur.num("temperature_2m"))).put2("text", text == null ? "" : text)
            .put2("wind", (double) Math.round(cur.num("wind_speed_10m"))).put2("hi", firstRound(day.arr("temperature_2m_max")))
            .put2("lo", firstRound(day.arr("temperature_2m_min"))).put2("unit", "C".equals(units) ? "C" : "F");
      }, true, false);
    } catch (Exception e) { return null; }
  }
  static Double firstRound(JArr a) { return a == null || a.isEmpty() || !(a.get(0) instanceof Number) ? null : (double) Math.round(((Number) a.get(0)).doubleValue()); }

  static double haversineKm(double la1, double lo1, double la2, double lo2) {
    double R = 6371, r = Math.PI / 180, dLat = (la2 - la1) * r, dLon = (lo2 - lo1) * r;
    double x = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(la1 * r) * Math.cos(la2 * r) * Math.pow(Math.sin(dLon / 2), 2);
    return 2 * R * Math.asin(Math.sqrt(x));
  }

  Double driveSeconds(double lat, double lon, Object toLatO, Object toLonO) {
    if (!(toLatO instanceof Number) || !(toLonO instanceof Number)) return null;
    double tl = ((Number) toLatO).doubleValue(), tn = ((Number) toLonO).doubleValue();
    double km = haversineKm(lat, lon, tl, tn);
    if (km < 1.5) return 0.0;
    try {
      return (Double) cached(String.format(Locale.US, "r:%.3f,%.3f>%.2f,%.2f", lat, lon, tl, tn), v -> 20 * MIN, () -> {
        JObj r = (JObj) getJson(String.format(Locale.US, "%s/route/v1/driving/%.5f,%.5f;%.5f,%.5f?overview=false", osrmBase, lon, lat, tn, tl), null);
        JArr routes = r.arr("routes");
        if (routes == null || routes.isEmpty()) throw new Exception("no route");
        return (double) Math.round(routes.obj(0).num("duration"));
      }, false, false);
    } catch (Exception e) { return (double) Math.round(km * 1.4 / 45 * 3600); }
  }

  // ---------------- transit ----------------
  public JObj transit(double lat, double lon, double radius, String apt, int tzo, int n) throws Exception {
    if (transitKey().isEmpty()) throw new Exception("Add your Transitland key in the companion app");
    final Map<String, String> H = Collections.singletonMap("apikey", transitKey());
    final double r = Math.min(radius, 3000);
    @SuppressWarnings("unchecked")
    List<JObj> stops = (List<JObj>) cached(String.format(Locale.US, "s:%.3f,%.3f:%.0f", lat, lon, r), v -> 360 * MIN, () -> {
      JObj res = (JObj) getJson(String.format(Locale.US, "%s/stops?lat=%.5f&lon=%.5f&radius=%.0f&limit=30", transitBase, lat, lon, r), H);
      List<JObj> out = new ArrayList<>();
      for (Object o : res.arrOrEmpty("stops")) {
        JObj s = (JObj) o;
        if (s.containsKey("location_type") && s.num("location_type") != 0 && !Double.isNaN(s.num("location_type"))) continue;
        JArr c = s.objOrEmpty("geometry").arrOrEmpty("coordinates");
        out.add(new JObj().put2("key", s.str("onestop_id") != null ? s.str("onestop_id") : s.str("id")).put2("name", s.str("stop_name"))
            .put2("code", s.str("stop_code")).put2("lon", c.size() > 1 ? c.get(0) : null).put2("lat", c.size() > 1 ? c.get(1) : null));
      }
      return out;
    }, false, false);

    Map<String, JObj> byName = new LinkedHashMap<>();
    for (JObj s : stops) {
      double d = s.get("lat") instanceof Number ? haversineKm(lat, lon, s.num("lat"), s.num("lon")) * 1000 : 9e9;
      JObj prev = byName.get(s.str("name"));
      if (prev == null) { JArr keys = new JArr(); keys.add(s.str("key")); byName.put(s.str("name"), new JObj().put2("name", s.str("name")).put2("code", s.str("code")).put2("dist", d).put2("keys", keys)); }
      else { prev.arr("keys").add(s.str("key")); prev.put("dist", Math.min(prev.num("dist"), d)); }
    }
    List<JObj> near = new ArrayList<>(byName.values());
    near.sort((a, b) -> Double.compare(a.num("dist"), b.num("dist")));
    if (near.size() > n) near = near.subList(0, n);

    final long now = System.currentTimeMillis();
    final String APT = apt == null ? "" : apt.toUpperCase(Locale.US);
    List<Future<JObj>> futs = new ArrayList<>();
    for (JObj st : near) futs.add(pool.submit(() -> stopDepartures(st, H, now, APT, tzo)));
    JArr result = new JArr();
    for (Future<JObj> f : futs) { try { JObj s = f.get(); if (!s.arrOrEmpty("lines").isEmpty()) result.add(s); } catch (Exception ignored) { } }
    return new JObj().put2("at", (double) now).put2("stops", result);
  }

  private JObj stopDepartures(JObj st, Map<String, String> H, long now, String apt, int tzo) {
    List<JObj> deps = new ArrayList<>();
    JArr keys = st.arr("keys");
    for (int i = 0; i < Math.min(4, keys.size()); i++) {
      try {
        JObj r = (JObj) getJson(transitBase + "/stops/" + enc(String.valueOf(keys.get(i))) + "/departures?next=5400&limit=12", H);
        for (Object so : r.arrOrEmpty("stops")) for (Object dop : ((JObj) so).arrOrEmpty("departures")) {
          JObj d = (JObj) dop;
          JObj dp = d.obj("departure") != null ? d.obj("departure") : d.objOrEmpty("arrival");
          double ms = Logic.parseIso(dp.str("estimated_utc") != null ? dp.str("estimated_utc") : dp.str("scheduled_utc"));
          if (!Logic.ok(ms)) {
            String hhmm = dp.str("estimated") != null ? dp.str("estimated") : dp.str("scheduled");
            String date = d.str("service_date") != null ? d.str("service_date") : d.str("date");
            if (hhmm != null && date != null) {
              try {
                String[] p = hhmm.split(":"); String[] q = date.split("-");
                ms = java.time.LocalDateTime.of(Integer.parseInt(q[0]), Integer.parseInt(q[1]), Integer.parseInt(q[2]), 0, 0)
                    .plusHours(Integer.parseInt(p[0])).plusMinutes(Integer.parseInt(p[1]))
                    .toInstant(java.time.ZoneOffset.UTC).toEpochMilli() + tzo * MIN;
              } catch (Exception ignored) { }
            }
          }
          if (!Logic.ok(ms) || ms < now - MIN) continue;
          JObj trip = d.objOrEmpty("trip"), route = trip.objOrEmpty("route");
          String head = d.str("stop_headsign") != null ? d.str("stop_headsign") : trip.str("trip_headsign") != null ? trip.str("trip_headsign") : route.str("route_long_name") != null ? route.str("route_long_name") : "";
          String longName = route.str("route_long_name") == null ? "" : route.str("route_long_name");
          String rname = route.str("route_short_name") != null ? route.str("route_short_name") : (!longName.isEmpty() ? longName : "?");
          boolean rt = (dp.str("estimated") != null || dp.str("estimated_utc") != null) && !"STATIC".equals(d.str("schedule_relationship"));
          boolean airport = (head + " " + longName).toLowerCase(Locale.US).matches(".*(airport|terminal).*") || (!apt.isEmpty() && (head + longName).toUpperCase(Locale.US).contains(apt));
          deps.add(new JObj().put2("route", rname).put2("head", head).put2("ms", ms).put2("rt", rt).put2("airport", airport));
        }
      } catch (Exception ignored) { }
    }
    deps.sort((a, b) -> Double.compare(a.num("ms"), b.num("ms")));
    Map<String, JObj> groups = new LinkedHashMap<>();
    for (JObj d : deps) {
      String g = d.str("route") + "|" + d.str("head");
      JObj G = groups.get(g);
      if (G == null) { G = new JObj().put2("route", d.str("route")).put2("head", d.str("head")).put2("airport", d.get("airport")).put2("rt", d.get("rt")).put2("mins", new JArr()); groups.put(g, G); }
      if (G.arr("mins").size() < 3) G.arr("mins").add((double) Math.max(0, Math.round((d.num("ms") - now) / MIN)));
      if (d.bool("rt")) G.put("rt", true);
    }
    List<JObj> lines = new ArrayList<>(groups.values());
    lines.sort((a, b) -> {
      int ap = Boolean.compare(b.bool("airport"), a.bool("airport"));
      return ap != 0 ? ap : Double.compare(((Number) a.arr("mins").get(0)).doubleValue(), ((Number) b.arr("mins").get(0)).doubleValue());
    });
    JArr la = new JArr(); la.addAll(lines);
    double dist = st.num("dist");
    return new JObj().put2("name", st.str("name")).put2("code", st.str("code")).put2("dist", (double) Math.round(dist))
        .put2("walkMin", (double) Math.max(1, Math.round(dist / 80))).put2("lines", la);
  }

  // ---------------- trip + bundle ----------------
  public JObj loadTrip() { return Json.parseObj(store.get("trip")); }

  public JObj bundle(JObj body) {
    JObj trip = body.objOrEmpty("trip");
    JObj prev = loadTrip();
    JObj s = Logic.settings(trip.obj("settings"));
    JArr legs = liveLegs(trip, body.bool("force"));
    boolean hasLoc = body.get("lat") instanceof Number && body.get("lon") instanceof Number;
    JObj loc = hasLoc ? new JObj().put2("lat", body.get("lat")).put2("lon", body.get("lon")).put2("at", (double) System.currentTimeMillis()) : prev.obj("loc");
    Double driveSec = null;
    JObj first = legs.isEmpty() ? null : legs.obj(0);
    if (loc != null && first != null && !trip.bool("atAirport")) driveSec = driveSeconds(loc.num("lat"), loc.num("lon"), first.objOrEmpty("from").get("lat"), first.objOrEmpty("from").get("lon"));
    // Save what the background monitor needs.
    JObj saved = new JObj().put2("legs", trip.arrOrEmpty("legs")).put2("settings", trip.objOrEmpty("settings")).put2("atAirport", trip.bool("atAirport"))
        .put2("loc", loc).put2("driveSec", driveSec).put2("savedAt", (double) System.currentTimeMillis());
    store.put("trip", Json.stringify(saved));

    int idx = Logic.activeLegIndex(legs, System.currentTimeMillis());
    JObj act = legs.isEmpty() ? new JObj() : legs.obj(idx);
    JObj last = legs.isEmpty() ? new JObj() : legs.obj(legs.size() - 1);
    JObj res = new JObj().put2("at", (double) System.currentTimeMillis()).put2("legs", legs).put2("driveSec", driveSec);
    res.put("delays", airportDelays(act.objOrEmpty("from").str("icao")));
    res.put("destWx", weather(last.objOrEmpty("to").get("lat"), last.objOrEmpty("to").get("lon"), s.str("units")));
    res.put("originWx", weather(act.objOrEmpty("from").get("lat"), act.objOrEmpty("from").get("lon"), s.str("units")));
    return res;
  }

  // ---------------- background alerts ----------------
  /** Returns the next alert worth showing (and records it as sent), or null. */
  public Logic.Alert nextAlert() {
    JObj trip = loadTrip();
    if (trip.arrOrEmpty("legs").isEmpty()) return null;
    JObj s = Logic.settings(trip.obj("settings"));
    JArr legs = liveLegs(trip, false);
    double now = System.currentTimeMillis();
    JArr sentArr = Json.parse(store.get("sent")) instanceof JArr ? (JArr) Json.parse(store.get("sent")) : new JArr();
    Set<String> sent = new HashSet<>(); for (Object o : sentArr) sent.add(String.valueOf(o));
    double driveSec = trip.get("driveSec") instanceof Number ? trip.num("driveSec") : Double.NaN;

    Logic.Alert pick = null;
    List<Object[]> snaps = new ArrayList<>();
    for (int i = 0; i < legs.size(); i++) {
      JObj leg = legs.obj(i);
      if (leg.containsKey("error")) continue;
      Logic.Timeline tl = Logic.timeline(leg, s, now, driveSec, trip.bool("atAirport"), i == 0, i > 0 ? legs.obj(i - 1) : null);
      if (tl.phase.equals("arrived") && (leg.objOrEmpty("to").str("baggage") == null || now - Logic.arrTime(leg) > 90 * MIN)) continue;
      String snapKey = "snap:" + leg.str("num") + ":" + leg.str("date");
      String ps = store.get(snapKey);
      JObj prev = ps == null ? null : Json.parseObj(ps);
      List<Logic.Alert> alerts = Logic.alertsFor(leg, tl, now, prev);
      for (Logic.Alert a : alerts) if (!sent.contains(a.id)) { if (pick == null || a.pri > pick.pri) pick = a; break; }
      snaps.add(new Object[]{snapKey, prev, leg, alerts});
    }
    if (pick != null) {
      sent.add(pick.id); sentArr.add(pick.id);
      while (sentArr.size() > 150) sentArr.remove(0);
      store.put("sent", Json.stringify(sentArr));
    }
    for (Object[] sn : snaps) {
      JObj prev = (JObj) sn[1]; JObj next = Logic.snapshot((JObj) sn[2]);
      @SuppressWarnings("unchecked") List<Logic.Alert> alerts = (List<Logic.Alert>) sn[3];
      for (String f : new String[]{"gate", "terminal"}) {
        String tag = f.equals("gate") ? ":gate:" : ":term:";
        for (Logic.Alert a : alerts) if (a.id.contains(tag) && !sent.contains(a.id)) { next.put(f, prev == null ? null : prev.get(f)); break; }
      }
      if (prev == null || !Json.stringify(next).equals(Json.stringify(prev))) store.put((String) sn[0], Json.stringify(next));
    }
    return pick;
  }

  /** How long the monitor should sleep before checking again. */
  public long monitorIntervalMs() {
    JObj trip = loadTrip();
    if (trip.arrOrEmpty("legs").isEmpty()) return (long) (15 * MIN);
    return (long) MIN;
  }

  // ---------------- request routing (used by LocalServer) ----------------
  public Resp handle(String method, String path, Map<String, String> q, String bodyStr, String tokenHeader) {
    try {
      if (path.equals("/") || path.equals("/health")) {
        return new Resp(200, Json.stringify(new JObj().put2("ok", true).put2("name", "flight-hud-companion")
            .put2("keys", new JObj().put2("adb", !adbKey().isEmpty()).put2("transit", !transitKey().isEmpty()))));
      }
      JObj body = bodyStr == null || bodyStr.isEmpty() ? new JObj() : Json.parseObj(bodyStr);
      String tok = tokenHeader != null ? tokenHeader : q.containsKey("t") ? q.get("t") : body.str("t");
      if (token().isEmpty() || !token().equals(tok)) return new Resp(401, "{\"error\":\"bad token - copy it from the companion app\"}");
      switch (path) {
        case "/flight": {
          JObj r = fetchFlight(q.get("num"), q.get("date"), false);
          return new Resp(200, Json.stringify(r));
        }
        case "/bundle": return new Resp(200, Json.stringify(bundle(body)));
        case "/transit": {
          double lat = Double.parseDouble(q.getOrDefault("lat", "NaN")), lon = Double.parseDouble(q.getOrDefault("lon", "NaN"));
          if (!Logic.ok(lat) || !Logic.ok(lon)) return new Resp(400, "{\"error\":\"lat/lon required\"}");
          int tzo = 0; try { tzo = Integer.parseInt(q.getOrDefault("tzo", "0")); } catch (Exception ignored) { }
          int n = 4; try { n = Integer.parseInt(q.getOrDefault("n", "4")); } catch (Exception ignored) { }
          return new Resp(200, Json.stringify(transit(lat, lon, Double.parseDouble(q.getOrDefault("r", "800")), q.get("apt"), tzo, n)));
        }
        default: return new Resp(404, "{\"error\":\"not found\"}");
      }
    } catch (Exception e) {
      lastError = e.getMessage();
      return new Resp(500, Json.stringify(new JObj().put2("error", String.valueOf(e.getMessage()))));
    }
  }

  public void shutdown() { pool.shutdownNow(); }
  static String utf8(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
}
