package com.flighthud.companion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tiny dependency-free JSON: JObj (object), JArr (array), String, Double, Boolean, null. */
public final class Json {
  private Json() {}

  public static final class JObj extends LinkedHashMap<String, Object> {
    public JObj() { super(); }
    public JObj(Map<String, Object> m) { super(m); }
    public JObj put2(String k, Object v) { put(k, v); return this; }
    public String str(String k) { Object v = get(k); return v == null ? null : (v instanceof Double ? numToString((Double) v) : v.toString()); }
    public double num(String k) { Object v = get(k); if (v instanceof Number) return ((Number) v).doubleValue(); if (v instanceof String) { try { return Double.parseDouble((String) v); } catch (Exception e) { return Double.NaN; } } return Double.NaN; }
    public boolean bool(String k) { Object v = get(k); return v instanceof Boolean ? (Boolean) v : v != null && !"false".equals(v.toString()) && !"".equals(v.toString()) && !"0".equals(v.toString()); }
    public JObj obj(String k) { Object v = get(k); return v instanceof JObj ? (JObj) v : null; }
    public JObj objOrEmpty(String k) { JObj o = obj(k); return o == null ? new JObj() : o; }
    public JArr arr(String k) { Object v = get(k); return v instanceof JArr ? (JArr) v : null; }
    public JArr arrOrEmpty(String k) { JArr a = arr(k); return a == null ? new JArr() : a; }
    public JObj copy() { return (JObj) parse(stringify(this)); }
  }

  public static final class JArr extends ArrayList<Object> {
    public JObj obj(int i) { Object v = get(i); return v instanceof JObj ? (JObj) v : null; }
  }

  static String numToString(double d) {
    if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
    return Double.toString(d);
  }

  // ---------- stringify ----------
  public static String stringify(Object v) { StringBuilder sb = new StringBuilder(); write(sb, v); return sb.toString(); }

  @SuppressWarnings("unchecked")
  private static void write(StringBuilder sb, Object v) {
    if (v == null) { sb.append("null"); return; }
    if (v instanceof String) { quote(sb, (String) v); return; }
    if (v instanceof Boolean) { sb.append(v.toString()); return; }
    if (v instanceof Number) {
      double d = ((Number) v).doubleValue();
      if (Double.isNaN(d) || Double.isInfinite(d)) sb.append("null"); else sb.append(numToString(d));
      return;
    }
    if (v instanceof Map) {
      sb.append('{'); boolean first = true;
      for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
        if (!first) sb.append(','); first = false;
        quote(sb, e.getKey()); sb.append(':'); write(sb, e.getValue());
      }
      sb.append('}'); return;
    }
    if (v instanceof List) {
      sb.append('['); boolean first = true;
      for (Object o : (List<Object>) v) { if (!first) sb.append(','); first = false; write(sb, o); }
      sb.append(']'); return;
    }
    quote(sb, v.toString());
  }

  private static void quote(StringBuilder sb, String s) {
    sb.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"': sb.append("\\\""); break;
        case '\\': sb.append("\\\\"); break;
        case '\n': sb.append("\\n"); break;
        case '\r': sb.append("\\r"); break;
        case '\t': sb.append("\\t"); break;
        default:
          if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c);
      }
    }
    sb.append('"');
  }

  // ---------- parse ----------
  public static Object parse(String s) {
    if (s == null) return null;
    Parser p = new Parser(s);
    p.ws();
    if (p.i >= s.length()) return null;
    Object v = p.value();
    return v;
  }
  public static JObj parseObj(String s) { try { Object o = parse(s); return o instanceof JObj ? (JObj) o : new JObj(); } catch (RuntimeException e) { return new JObj(); } }

  private static final class Parser {
    final String s; int i = 0;
    Parser(String s) { this.s = s; }
    void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
    RuntimeException err(String m) { return new IllegalArgumentException("JSON " + m + " at " + i); }
    Object value() {
      ws();
      if (i >= s.length()) throw err("eof");
      char c = s.charAt(i);
      if (c == '{') return object();
      if (c == '[') return array();
      if (c == '"') return string();
      if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
      if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
      if (s.startsWith("null", i)) { i += 4; return null; }
      return number();
    }
    JObj object() {
      JObj o = new JObj(); i++; ws();
      if (i < s.length() && s.charAt(i) == '}') { i++; return o; }
      while (true) {
        ws(); String k = string(); ws();
        if (i >= s.length() || s.charAt(i) != ':') throw err("expected :");
        i++; o.put(k, value()); ws();
        if (i >= s.length()) throw err("eof in object");
        char c = s.charAt(i++);
        if (c == '}') return o;
        if (c != ',') throw err("expected , or }");
      }
    }
    JArr array() {
      JArr a = new JArr(); i++; ws();
      if (i < s.length() && s.charAt(i) == ']') { i++; return a; }
      while (true) {
        a.add(value()); ws();
        if (i >= s.length()) throw err("eof in array");
        char c = s.charAt(i++);
        if (c == ']') return a;
        if (c != ',') throw err("expected , or ]");
      }
    }
    String string() {
      if (s.charAt(i) != '"') throw err("expected string");
      i++;
      StringBuilder sb = new StringBuilder();
      while (i < s.length()) {
        char c = s.charAt(i++);
        if (c == '"') return sb.toString();
        if (c == '\\') {
          char e = s.charAt(i++);
          switch (e) {
            case 'n': sb.append('\n'); break;
            case 't': sb.append('\t'); break;
            case 'r': sb.append('\r'); break;
            case 'b': sb.append('\b'); break;
            case 'f': sb.append('\f'); break;
            case 'u': sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
            default: sb.append(e);
          }
        } else sb.append(c);
      }
      throw err("unterminated string");
    }
    Double number() {
      int st = i;
      while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
      if (st == i) throw err("unexpected char '" + s.charAt(i) + "'");
      return Double.parseDouble(s.substring(st, i));
    }
  }
}
