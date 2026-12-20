package com.flighthud.companion;

import com.flighthud.companion.Json.JArr;
import com.flighthud.companion.Json.JObj;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/** Java port of shared/logic.js (timeline + alerts). Times are epoch millis as double; NaN = unknown. */
public final class Logic {
  private Logic() {}
  static final double MIN = 60000;

  // ---------- settings ----------
  static JObj defaults() {
    return new JObj()
        .put2("bufferDomMin", 120.0).put2("bufferIntlMin", 180.0)
        .put2("bagCutoffDomMin", 45.0).put2("bagCutoffIntlMin", 60.0)
        .put2("boardLeadDomMin", 30.0).put2("boardLeadIntlMin", 45.0)
        .put2("gateCloseMin", 15.0)
        .put2("minConnectDomMin", 45.0).put2("minConnectIntlMin", 75.0)
        .put2("trafficFactor", 1.25).put2("extraMin", 10.0)
        .put2("checkingBag", false).put2("trustDelays", false).put2("units", "F");
  }
  static JObj settings(JObj s) {
    JObj out = defaults();
    if (s != null) for (String k : s.keySet()) { Object v = s.get(k); if (v != null && !"".equals(v)) out.put(k, v); }
    return out;
  }

  // ---------- time helpers ----------
  static boolean ok(double d) { return !Double.isNaN(d) && !Double.isInfinite(d); }

  static double parseIso(String s) {
    if (s == null || s.isEmpty()) return Double.NaN;
    try {
      String x = s.trim().replace(' ', 'T');
      // "2026-12-20T00:40Z" -> add seconds
      if (x.matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(Z|[+-].*)$")) x = x.substring(0, 16) + ":00" + x.substring(16);
      if (x.endsWith("Z") || x.matches(".*[+-]\\d{2}:\\d{2}$")) return ZonedDateTime.parse(x.endsWith("Z") ? x : x, java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli();
      return Instant.parse(x + "Z").toEpochMilli();
    } catch (Exception e) {
      try { return Instant.parse(s).toEpochMilli(); } catch (Exception e2) { return Double.NaN; }
    }
  }
  static String toIso(double ms) { return ok(ms) ? Instant.ofEpochMilli((long) ms).toString() : null; }

  static double t(JObj leg, String k) { return leg == null ? Double.NaN : parseIso(leg.str(k)); }

  static double depTime(JObj leg) { for (String k : new String[]{"actualDep", "estDep", "schedDep"}) { double v = t(leg, k); if (ok(v)) return v; } return Double.NaN; }
  static double arrTime(JObj leg) { for (String k : new String[]{"actualArr", "estArr", "schedArr"}) { double v = t(leg, k); if (ok(v)) return v; } return Double.NaN; }
  static int delayMin(JObj leg) { double s = t(leg, "schedDep"), d = depTime(leg); return ok(s) && ok(d) ? (int) Math.round((d - s) / MIN) : 0; }

  static boolean isIntl(JObj leg) {
    String a = leg.objOrEmpty("from").str("country"), b = leg.objOrEmpty("to").str("country");
    return a != null && b != null && !a.equals(b);
  }

  static ZoneId zone(String tz) { try { return tz == null ? ZoneId.systemDefault() : ZoneId.of(tz); } catch (Exception e) { return ZoneId.systemDefault(); } }

  static double localHHMMToMs(String hhmm, double refMs, String tz) {
    if (hhmm == null || !ok(refMs)) return Double.NaN;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{1,2}):(\\d{2})$").matcher(hhmm.trim());
    if (!m.find()) return Double.NaN;
    int target = Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2));
    ZonedDateTime z = Instant.ofEpochMilli((long) refMs).atZone(zone(tz));
    int local = z.getHour() * 60 + z.getMinute();
    int diff = target - local;
    if (diff > 720) diff -= 1440;
    if (diff < -720) diff += 1440;
    return refMs + diff * MIN;
  }

  static int activeLegIndex(JArr legs, double now) {
    for (int i = 0; i < legs.size(); i++) {
      JObj l = legs.obj(i);
      if ("Canceled".equals(l.str("status"))) continue;
      boolean arrived = "Arrived".equals(l.str("status")) || (ok(arrTime(l)) && arrTime(l) < now - 5 * MIN);
      if (!arrived) return i;
    }
    return Math.max(0, legs.size() - 1);
  }

  // ---------- timeline ----------
  static final class Timeline {
    boolean intl; double sched, dep, boardAt, gateClose, bagCutoff = Double.NaN, arriveBy, leaveBy = Double.NaN;
    double driveMin = Double.NaN; String phase; int delay;
    Double layoverMin; boolean cnxTight, cnxMissed; String cnxAirport;
  }

  static Timeline timeline(JObj leg, JObj s, double now, double driveSec, boolean atAirport, boolean isFirstLeg, JObj prevLeg) {
    Timeline tl = new Timeline();
    tl.intl = isIntl(leg);
    tl.sched = t(leg, "schedDep");
    tl.dep = depTime(leg);
    tl.delay = delayMin(leg);
    String tz = leg.objOrEmpty("from").str("tz");
    double boardLead = s.num(tl.intl ? "boardLeadIntlMin" : "boardLeadDomMin");
    double override = s.str("boardingTime") != null ? localHHMMToMs(s.str("boardingTime"), ok(tl.dep) ? tl.dep : tl.sched, tz) : Double.NaN;
    tl.boardAt = ok(override) ? override + Math.max(0, tl.delay) * MIN : tl.dep - boardLead * MIN;
    tl.gateClose = tl.dep - s.num("gateCloseMin") * MIN;
    if (s.bool("checkingBag")) tl.bagCutoff = tl.sched - s.num(tl.intl ? "bagCutoffIntlMin" : "bagCutoffDomMin") * MIN;
    double basis = s.bool("trustDelays") ? tl.dep : tl.sched;
    tl.arriveBy = basis - s.num(tl.intl ? "bufferIntlMin" : "bufferDomMin") * MIN;
    if (ok(tl.bagCutoff)) tl.arriveBy = Math.min(tl.arriveBy, tl.bagCutoff - 20 * MIN);
    if (ok(driveSec)) tl.driveMin = Math.round(driveSec * s.num("trafficFactor") / 60);
    if (isFirstLeg && ok(tl.driveMin)) tl.leaveBy = tl.arriveBy - (tl.driveMin + s.num("extraMin")) * MIN;

    String st = leg.str("status") == null ? "Unknown" : leg.str("status");
    double actualDep = t(leg, "actualDep");
    if (st.equals("Canceled") || st.equals("CanceledUncertain")) tl.phase = "canceled";
    else if (st.equals("Diverted")) tl.phase = "diverted";
    else if (st.equals("Arrived")) tl.phase = "arrived";
    else if (st.equals("Departed") || st.equals("EnRoute") || st.equals("Approaching") || (ok(actualDep) && actualDep < now)) tl.phase = "inflight";
    else if (now >= tl.gateClose) tl.phase = "gateclosed";
    else if (now >= tl.boardAt || st.equals("Boarding")) tl.phase = "boarding";
    else if (!isFirstLeg) tl.phase = "connecting";
    else if (atAirport) tl.phase = "airport";
    else if (ok(tl.leaveBy) && now >= tl.leaveBy) tl.phase = "leavenow";
    else tl.phase = "home";

    if (prevLeg != null) {
      double arr = arrTime(prevLeg);
      if (ok(arr) && ok(tl.dep)) {
        tl.layoverMin = (double) Math.round((tl.dep - arr) / MIN);
        double minC = s.num(tl.intl || isIntl(prevLeg) ? "minConnectIntlMin" : "minConnectDomMin");
        tl.cnxTight = tl.layoverMin < minC;
        tl.cnxMissed = tl.layoverMin < 15;
      }
      tl.cnxAirport = leg.objOrEmpty("from").str("iata");
    }
    return tl;
  }

  // ---------- alerts ----------
  public static final class Alert {
    public final String id; public final int pri; public final String title; public final String text;
    Alert(String id, int pri, String title, String text) { this.id = id; this.pri = pri; this.title = title; this.text = text; }
  }

  static List<Alert> alertsFor(JObj leg, Timeline tl, double now, JObj prev) {
    List<Alert> a = new ArrayList<>();
    String num = leg.str("num");
    String L = num + (leg.str("date") != null ? ":" + leg.str("date") : "");
    JObj f = leg.objOrEmpty("from"), to = leg.objOrEmpty("to");
    String tz = f.str("tz"), gate = f.str("gate"), term = f.str("terminal");
    String gateTbd = gate != null ? gate : "TBD";
    String prevGate = prev == null ? null : prev.str("gate"), prevTerm = prev == null ? null : prev.str("terminal");

    if (tl.phase.equals("canceled")) a.add(new Alert(L + ":canceled", 100, num + " CANCELED", "Contact the airline or rebook in its app."));
    if (tl.phase.equals("diverted")) a.add(new Alert(L + ":diverted", 95, num + " DIVERTED", "Check the airline app for the new arrival airport."));
    if (tl.cnxMissed) a.add(new Alert(L + ":cnx-missed", 92, "Connection at risk", "Only " + fmtDur(tl.layoverMin) + " to connect at " + tl.cnxAirport + "."));
    if (gate != null && prevGate != null && !prevGate.equals(gate))
      a.add(new Alert(L + ":gate:" + gate, 90, "GATE CHANGE " + num, "Now gate " + gate + " (was " + prevGate + ")" + (term != null ? ", terminal " + term : "") + "."));
    else if (gate != null && prevGate == null)
      a.add(new Alert(L + ":gate:" + gate, 60, num + " gate " + gate, "Gate assigned" + (term != null ? ", terminal " + term : "") + "."));
    if (term != null && prevTerm != null && !prevTerm.equals(term))
      a.add(new Alert(L + ":term:" + term, 88, "TERMINAL CHANGE " + num, "Now terminal " + term + " (was " + prevTerm + ")."));
    int bucket = (Math.max(0, tl.delay) / 15) * 15;
    if (bucket >= 15) a.add(new Alert(L + ":delay:" + bucket, 80, num + " delayed " + fmtDur(tl.delay), "Departs " + fmtClock(tl.dep, tz) + " (sched " + fmtClock(tl.sched, tz) + ")."));
    if (prev != null && prev.num("delay") >= 15 && tl.delay < 5) a.add(new Alert(L + ":ontime-again", 70, num + " back on time", "Departs " + fmtClock(tl.dep, tz) + "."));
    if (tl.cnxTight && !tl.cnxMissed) a.add(new Alert(L + ":cnx-tight", 75, "Tight connection", fmtDur(tl.layoverMin) + " at " + tl.cnxAirport + ". Dep gate " + gateTbd + "."));
    if (tl.phase.equals("leavenow")) a.add(new Alert(L + ":leave", 85, "Time to leave", "Leave now for " + f.str("iata") + ": ~" + fmtDur(tl.driveMin) + " drive."));
    else if (tl.phase.equals("home") && ok(tl.leaveBy) && tl.leaveBy - now <= 15 * MIN) a.add(new Alert(L + ":leave15", 65, "Leave in 15 min", "Leave by " + fmtClock(tl.leaveBy, tz) + " for " + f.str("iata") + "."));
    if (ok(tl.bagCutoff) && now < tl.bagCutoff && tl.bagCutoff - now <= 20 * MIN) a.add(new Alert(L + ":bag", 78, "Bag drop closing", "Bag drop closes " + fmtClock(tl.bagCutoff, tz) + "."));
    if ("Boarding".equals(leg.str("status")) || tl.phase.equals("boarding")) a.add(new Alert(L + ":boarding", 87, num + " boarding", "Gate " + gateTbd + ". Door closes " + fmtClock(tl.gateClose, tz) + "."));
    else if ((tl.phase.equals("home") || tl.phase.equals("airport") || tl.phase.equals("connecting")) && tl.boardAt - now <= 20 * MIN && tl.boardAt > now)
      a.add(new Alert(L + ":board20", 72, "Boarding soon", "Boards " + fmtClock(tl.boardAt, tz) + " at gate " + gateTbd + "."));
    if ("GateClosed".equals(leg.str("status"))) a.add(new Alert(L + ":gateclosed", 86, num + " gate closed", num + " gate closed."));
    if (to.str("baggage") != null && tl.phase.equals("arrived")) a.add(new Alert(L + ":belt:" + to.str("baggage"), 50, "Bags: belt " + to.str("baggage"), to.str("iata") + " baggage claim."));
    a.sort((x, y) -> y.pri - x.pri);
    return a;
  }

  static JObj snapshot(JObj leg) {
    JObj f = leg.objOrEmpty("from");
    return new JObj().put2("gate", f.str("gate")).put2("terminal", f.str("terminal"))
        .put2("delay", (double) Math.max(0, delayMin(leg))).put2("status", leg.str("status"));
  }

  // ---------- formatting ----------
  static String fmtClock(double ms, String tz) {
    if (!ok(ms)) return "--";
    ZonedDateTime z = Instant.ofEpochMilli((long) ms).atZone(zone(tz));
    int h = z.getHour() % 12; if (h == 0) h = 12;
    return h + ":" + String.format("%02d", z.getMinute()) + (z.getHour() < 12 ? "a" : "p");
  }
  static String fmtDur(Double min) { return min == null ? "--" : fmtDur(min.doubleValue()); }
  static String fmtDur(double min) {
    if (!ok(min)) return "--";
    boolean neg = min < 0; long m = Math.abs(Math.round(min));
    long h = m / 60; m = m % 60;
    String s = h > 0 ? h + "h" + String.format("%02d", m) : m + "m";
    return neg ? "-" + s : s;
  }
}
