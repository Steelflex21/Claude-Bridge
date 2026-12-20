package com.flighthud.companion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.flighthud.companion.Json.JArr;
import com.flighthud.companion.Json.JObj;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/** Plain-JVM tests for the Flight HUD engine (no Android needed). Runs in CI with testReleaseUnitTest. */
public class FlightCoreTest {
  static final double MIN = 60000;

  static Core.Store memStore() {
    Map<String, String> m = new HashMap<>();
    return new Core.Store() {
      public synchronized String get(String k) { return m.get(k); }
      public synchronized void put(String k, String v) { m.put(k, v); }
    };
  }

  static String iso(double ms) { return Instant.ofEpochMilli((long) ms).toString().substring(0, 16).replace('T', ' ') + "Z"; }

  /** An AeroDataBox-style flight record. */
  static JObj adb(String gate, double depMs, int delayMin) {
    String json = "{\"number\":\"DL 1234\",\"status\":\"Expected\",\"airline\":{\"name\":\"Delta Air Lines\"},\"aircraft\":{\"model\":\"A321neo\"},"
        + "\"departure\":{\"airport\":{\"iata\":\"JFK\",\"icao\":\"KJFK\",\"shortName\":\"JFK\",\"timeZone\":\"America/New_York\",\"countryCode\":\"US\",\"location\":{\"lat\":40.64,\"lon\":-73.78}},"
        + "\"scheduledTime\":{\"utc\":\"" + iso(depMs) + "\",\"local\":\"2026-12-20 19:40-05:00\"},\"revisedTime\":{\"utc\":\"" + iso(depMs + delayMin * MIN) + "\"},\"terminal\":\"4\",\"gate\":\"" + gate + "\"},"
        + "\"arrival\":{\"airport\":{\"iata\":\"ATL\",\"icao\":\"KATL\",\"timeZone\":\"America/New_York\",\"countryCode\":\"US\",\"location\":{\"lat\":33.64,\"lon\":-84.43}},"
        + "\"scheduledTime\":{\"utc\":\"" + iso(depMs + 150 * MIN) + "\"},\"baggageBelt\":null}}";
    return Json.parseObj(json);
  }

  @Test public void jsonRoundTrip() {
    JObj o = Json.parseObj("{\"a\":[1,2.5,\"x\\n\\u00e9\",true,null],\"b\":{\"c\":-3}}");
    assertEquals("{\"a\":[1,2.5,\"x\\n\u00e9\",true,null],\"b\":{\"c\":-3}}", Json.stringify(o));
    assertEquals(-3.0, o.obj("b").num("c"), 0);
  }

  @Test public void normalizesAeroDataBoxFlight() {
    double dep = System.currentTimeMillis() + 4 * 3600e3;
    JObj leg = Core.normLeg(adb("B22", dep, 25));
    assertEquals("DL1234", leg.str("num"));
    assertEquals("B22", leg.objOrEmpty("from").str("gate"));
    assertEquals("2026-12-20", leg.str("date"));
    assertEquals(25, Logic.delayMin(leg));
  }

  @Test public void timelineMath() {
    double now = System.currentTimeMillis();
    double dep = now + 4 * 3600e3;
    JObj leg = Core.normLeg(adb("B22", dep, 25));
    JObj s = Logic.settings(Json.parseObj("{\"checkingBag\":true}"));
    Logic.Timeline tl = Logic.timeline(leg, s, now, 2400, false, true, null);
    double sched = Logic.parseIso(leg.str("schedDep"));
    assertEquals(sched - 45 * MIN, tl.bagCutoff, 1);
    assertEquals(Math.min(sched - 120 * MIN, tl.bagCutoff - 20 * MIN), tl.arriveBy, 1);
    assertEquals(tl.arriveBy - (Math.round(2400 * 1.25 / 60) + 10) * MIN, tl.leaveBy, 1);
    assertEquals("home", tl.phase);
  }

  @Test public void gateChangeAlert() {
    double now = System.currentTimeMillis();
    JObj leg = Core.normLeg(adb("C4", now + 4 * 3600e3, 0));
    Logic.Timeline tl = Logic.timeline(leg, Logic.settings(null), now, Double.NaN, false, true, null);
    List<Logic.Alert> a = Logic.alertsFor(leg, tl, now, Json.parseObj("{\"gate\":\"B22\",\"terminal\":\"4\",\"delay\":0}"));
    assertTrue(a.get(0).title.startsWith("GATE CHANGE"));
    assertTrue(a.get(0).text.contains("C4") && a.get(0).text.contains("B22"));
  }

  @Test public void boardingTimeOverride() {
    double ref = Instant.parse("2026-12-21T00:40:00Z").toEpochMilli(); // 7:40p New York
    assertEquals(35.0, (ref - Logic.localHHMMToMs("19:05", ref, "America/New_York")) / MIN, 0.01);
  }

  @Test public void localServerChecksTokenAndCors() throws Exception {
    Core.Store st = memStore();
    st.put("token", "t0k");
    Core core = new Core(st);
    LocalServer srv = new LocalServer(core, 18788);
    srv.start();
    try {
      assertTrue(http("GET /health HTTP/1.1\r\n\r\n").contains("flight-hud-companion"));
      assertTrue(http("GET /flight?num=DL1 HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 401"));
      String pre = http("OPTIONS /bundle HTTP/1.1\r\nOrigin: https://x\r\n\r\n");
      assertTrue(pre.startsWith("HTTP/1.1 204"));
      assertTrue(pre.contains("Access-Control-Allow-Private-Network: true"));
      String body = "{\"trip\":{\"legs\":[]}}";
      String r = http("POST /bundle HTTP/1.1\r\nX-Token: t0k\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
      assertTrue(r, r.startsWith("HTTP/1.1 200"));
      assertNotNull(core.loadTrip().arr("legs"));
    } finally { srv.stop(); }
  }

  static String http(String req) throws Exception {
    try (Socket s = new Socket("127.0.0.1", 18788)) {
      OutputStream o = s.getOutputStream(); o.write(req.getBytes(StandardCharsets.UTF_8)); o.flush();
      InputStream in = s.getInputStream();
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
