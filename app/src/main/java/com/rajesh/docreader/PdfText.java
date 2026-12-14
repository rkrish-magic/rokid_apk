package com.rajesh.docreader;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Inflater;

/** Small dependency-free PDF text extractor (text PDFs with Flate streams). */
final class PdfText {

    static final class Ref { final int n; Ref(int n) { this.n = n; } }
    static final class Name { final String s; Name(String s) { this.s = s; } }
    static final class Op { final String s; Op(String s) { this.s = s; } }
    static final class StreamObj { Map<String, Object> dict; int start; int len; }
    static final Object EOF = new Object();

    private static final String[] CP1252 = new String[256];
    static {
        Charset cs;
        try { cs = Charset.forName("windows-1252"); } catch (Exception e) { cs = Charset.forName("ISO-8859-1"); }
        for (int i = 0; i < 256; i++) CP1252[i] = new String(new byte[]{(byte) i}, cs);
    }

    // ---------- object parser ----------
    static final class P {
        final byte[] b; int p; final int end;
        P(byte[] b, int p, int end) { this.b = b; this.p = p; this.end = end; }

        static boolean ws(int c) { return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32; }
        static boolean delim(int c) {
            return c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']' || c == '{' || c == '}' || c == '/' || c == '%';
        }

        void skipWs() {
            while (p < end) {
                int c = b[p] & 0xff;
                if (ws(c)) p++;
                else if (c == '%') { while (p < end && b[p] != 10 && b[p] != 13) p++; }
                else break;
            }
        }

        Object parse() {
            skipWs();
            if (p >= end) return EOF;
            int c = b[p] & 0xff;
            if (c == '<') {
                if (p + 1 < end && b[p + 1] == '<') { p += 2; return dict(); }
                p++; return hex();
            }
            if (c == '(') { p++; return lit(); }
            if (c == '/') { p++; return new Name(nameTok()); }
            if (c == '[') {
                p++;
                ArrayList<Object> l = new ArrayList<Object>();
                while (true) {
                    skipWs();
                    if (p >= end) break;
                    if (b[p] == ']') { p++; break; }
                    Object o = parse();
                    if (o == EOF) break;
                    l.add(o);
                }
                return l;
            }
            if (c == ']' || c == '>' || c == ')' || c == '{' || c == '}') { p++; return new Op(String.valueOf((char) c)); }
            if ((c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.') {
                int s = p;
                Double d = number();
                if (d == null) { p = s + 1; return new Op(String.valueOf((char) c)); }
                // reference lookahead: int int R
                if (d >= 0 && d == Math.floor(d) && isInt(s, p)) {
                    int save = p;
                    skipWs();
                    int s2 = p;
                    if (p < end && b[p] >= '0' && b[p] <= '9') {
                        while (p < end && b[p] >= '0' && b[p] <= '9') p++;
                        if (p > s2) {
                            skipWs();
                            if (p < end && b[p] == 'R' && (p + 1 >= end || ws(b[p + 1] & 0xff) || delim(b[p + 1] & 0xff))) {
                                p++;
                                return new Ref(d.intValue());
                            }
                        }
                    }
                    p = save;
                }
                return d;
            }
            // keyword / operator
            int s = p;
            while (p < end) {
                int k = b[p] & 0xff;
                if (ws(k) || delim(k)) break;
                p++;
            }
            if (p == s) { p++; return new Op("?"); }
            return new Op(new String(b, s, p - s, Charset.forName("ISO-8859-1")));
        }

        boolean isInt(int s, int e) {
            for (int i = s; i < e; i++) if (b[i] < '0' || b[i] > '9') return false;
            return e > s;
        }

        Double number() {
            int s = p;
            if (p < end && (b[p] == '+' || b[p] == '-')) p++;
            boolean dig = false;
            while (p < end && ((b[p] >= '0' && b[p] <= '9') || b[p] == '.')) { if (b[p] != '.') dig = true; p++; }
            if (!dig) return null;
            try { return Double.valueOf(new String(b, s, p - s, Charset.forName("ISO-8859-1"))); }
            catch (Exception e) { return 0.0; }
        }

        String nameTok() {
            StringBuilder sb = new StringBuilder();
            while (p < end) {
                int k = b[p] & 0xff;
                if (ws(k) || delim(k)) break;
                if (k == '#' && p + 2 < end) {
                    int h = hexv(b[p + 1]), l = hexv(b[p + 2]);
                    if (h >= 0 && l >= 0) { sb.append((char) (h * 16 + l)); p += 3; continue; }
                }
                sb.append((char) k);
                p++;
            }
            return sb.toString();
        }

        Map<String, Object> dict() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<String, Object>();
            while (true) {
                skipWs();
                if (p >= end) break;
                if (b[p] == '>' && p + 1 < end && b[p + 1] == '>') { p += 2; break; }
                Object k = parse();
                if (k == EOF) break;
                if (!(k instanceof Name)) continue;
                skipWs();
                if (p < end && b[p] == '>' && p + 1 < end && b[p + 1] == '>') { p += 2; break; }
                Object v = parse();
                if (v == EOF) break;
                m.put(((Name) k).s, v);
            }
            return m;
        }

        static int hexv(int c) {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }

        byte[] hex() {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int hi = -1;
            while (p < end) {
                int c = b[p++] & 0xff;
                if (c == '>') break;
                int v = hexv(c);
                if (v < 0) continue;
                if (hi < 0) hi = v; else { o.write(hi * 16 + v); hi = -1; }
            }
            if (hi >= 0) o.write(hi * 16);
            return o.toByteArray();
        }

        byte[] lit() {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int depth = 1;
            while (p < end) {
                int c = b[p++] & 0xff;
                if (c == '\\') {
                    if (p >= end) break;
                    int e = b[p++] & 0xff;
                    switch (e) {
                        case 'n': o.write(10); break;
                        case 'r': o.write(13); break;
                        case 't': o.write(9); break;
                        case 'b': o.write(8); break;
                        case 'f': o.write(12); break;
                        case 13: if (p < end && b[p] == 10) p++; break;
                        case 10: break;
                        default:
                            if (e >= '0' && e <= '7') {
                                int v = e - '0';
                                for (int i = 0; i < 2 && p < end && b[p] >= '0' && b[p] <= '7'; i++) v = v * 8 + (b[p++] - '0');
                                o.write(v & 0xff);
                            } else o.write(e);
                    }
                } else if (c == '(') { depth++; o.write(c); }
                else if (c == ')') { depth--; if (depth == 0) break; o.write(c); }
                else o.write(c);
            }
            return o.toByteArray();
        }
    }

    // ---------- document ----------
    private final byte[] data;
    private final HashMap<Integer, Object> objs = new HashMap<Integer, Object>();
    private final HashMap<Object, FontInfo> fonts = new HashMap<Object, FontInfo>();
    private final StringBuilder out = new StringBuilder();

    static final class FontInfo {
        boolean twoByte; int codeLen = 0;
        HashMap<Integer, String> toUni; String[] diff;
    }

    private PdfText(byte[] d) { data = d; }

    /** Returns extracted text; throws if the PDF cannot be parsed (e.g. encrypted). */
    static String extract(byte[] pdf) throws Exception {
        PdfText t = new PdfText(pdf);
        return t.run();
    }

    private static int indexOf(byte[] h, byte[] n, int from, int to) {
        outer:
        for (int i = from; i <= to - n.length; i++) {
            for (int j = 0; j < n.length; j++) if (h[i + j] != n[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static byte[] ascii(String s) { return s.getBytes(Charset.forName("ISO-8859-1")); }

    private String run() throws Exception {
        if (indexOf(data, ascii("/Encrypt"), 0, data.length) >= 0) throw new Exception("encrypted");
        scanObjects();
        expandObjStreams();
        ArrayList<Object[]> pages = new ArrayList<Object[]>();
        Map<String, Object> catalog = null;
        for (Object o : objs.values()) {
            Map<String, Object> d = asDict(o);
            if (d != null && isName(d.get("Type"), "Catalog") && d.get("Pages") != null) catalog = d;
        }
        if (catalog != null) walk(catalog.get("Pages"), null, 0, new HashSet<Integer>(), pages);
        if (pages.isEmpty()) {
            ArrayList<Integer> keys = new ArrayList<Integer>(objs.keySet());
            java.util.Collections.sort(keys);
            for (Integer k : keys) {
                Map<String, Object> d = asDict(objs.get(k));
                if (d != null && isName(d.get("Type"), "Page")) pages.add(new Object[]{d, d.get("Resources")});
            }
        }
        StringBuilder all = new StringBuilder();
        for (Object[] pg : pages) {
            @SuppressWarnings("unchecked")
            Map<String, Object> page = (Map<String, Object>) pg[0];
            Map<String, Object> res = asDict(resolve(pg[1]));
            byte[] content = contents(page.get("Contents"));
            out.setLength(0);
            first = true;
            try { interpret(content, res, 0); } catch (Exception e) { /* keep what we have */ }
            String t = reflow(out.toString());
            if (t.length() > 0) { all.append(t).append("\n\n"); }
        }
        return all.toString().trim();
    }

    private void scanObjects() {
        int n = data.length;
        int i = 0;
        while (i < n - 3) {
            if (data[i] == 'o' && data[i + 1] == 'b' && data[i + 2] == 'j'
                    && i > 0 && P.ws(data[i - 1] & 0xff)
                    && (i + 3 >= n || P.ws(data[i + 3] & 0xff) || P.delim(data[i + 3] & 0xff))) {
                // backtrack: "<num> <gen> obj"
                int q = i - 1;
                while (q >= 0 && P.ws(data[q] & 0xff)) q--;
                int ge = q;
                while (q >= 0 && data[q] >= '0' && data[q] <= '9') q--;
                if (q == ge || q < 0 || !P.ws(data[q] & 0xff)) { i += 3; continue; }
                while (q >= 0 && P.ws(data[q] & 0xff)) q--;
                int ne = q;
                while (q >= 0 && data[q] >= '0' && data[q] <= '9') q--;
                if (q == ne || ne - q > 9) { i += 3; continue; }
                int num;
                try { num = Integer.parseInt(new String(data, q + 1, ne - q, Charset.forName("ISO-8859-1"))); }
                catch (Exception e) { i += 3; continue; }
                P p = new P(data, i + 3, n);
                Object o;
                try { o = p.parse(); } catch (Exception e) { i += 3; continue; }
                p.skipWs();
                if (o instanceof Map && p.p + 6 <= n && data[p.p] == 's' && data[p.p + 1] == 't' && data[p.p + 2] == 'r'
                        && data[p.p + 3] == 'e' && data[p.p + 4] == 'a' && data[p.p + 5] == 'm') {
                    int s = p.p + 6;
                    if (s < n && data[s] == 13) s++;
                    if (s < n && data[s] == 10) s++;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> d = (Map<String, Object>) o;
                    StreamObj so = new StreamObj();
                    so.dict = d; so.start = s;
                    int len = -1;
                    Object L = d.get("Length");
                    if (L instanceof Double) {
                        int l = ((Double) L).intValue();
                        if (l >= 0 && s + l <= n) {
                            int e = s + l;
                            while (e < n && P.ws(data[e] & 0xff)) e++;
                            if (indexOf(data, ascii("endstream"), e, Math.min(n, e + 9)) == e) len = l;
                        }
                    }
                    if (len < 0) {
                        int e = indexOf(data, ascii("endstream"), s, n);
                        len = (e < 0 ? n : e) - s;
                    }
                    so.len = len;
                    objs.put(num, so);
                    i = s + len;
                } else {
                    objs.put(num, o);
                    i = Math.max(p.p, i + 3);
                }
            } else i++;
        }
    }

    private void expandObjStreams() {
        ArrayList<StreamObj> l = new ArrayList<StreamObj>();
        for (Object o : objs.values()) if (o instanceof StreamObj && isName(((StreamObj) o).dict.get("Type"), "ObjStm")) l.add((StreamObj) o);
        for (StreamObj so : l) {
            try {
                byte[] d = decode(so);
                int nObj = (int) num(resolve(so.dict.get("N")));
                int firstOff = (int) num(resolve(so.dict.get("First")));
                P h = new P(d, 0, Math.min(firstOff, d.length));
                for (int k = 0; k < nObj; k++) {
                    Object a = h.parse(), b = h.parse();
                    if (!(a instanceof Double) || !(b instanceof Double)) break;
                    int id = ((Double) a).intValue(), off = firstOff + ((Double) b).intValue();
                    if (off >= d.length || objs.containsKey(id)) continue;
                    Object o = new P(d, off, d.length).parse();
                    if (o != EOF) objs.put(id, o);
                }
            } catch (Exception e) { /* skip */ }
        }
    }

    private Object resolve(Object o) {
        int guard = 0;
        while (o instanceof Ref && guard++ < 20) o = objs.get(((Ref) o).n);
        return o;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asDict(Object o) {
        if (o instanceof Map) return (Map<String, Object>) o;
        if (o instanceof StreamObj) return ((StreamObj) o).dict;
        return null;
    }

    private static boolean isName(Object o, String s) { return o instanceof Name && ((Name) o).s.equals(s); }
    private static double num(Object o) { return o instanceof Double ? (Double) o : 0; }

    private void walk(Object node, Object inheritedRes, int depth, HashSet<Integer> seen, List<Object[]> pages) {
        if (depth > 40) return;
        if (node instanceof Ref) { if (!seen.add(((Ref) node).n)) return; }
        Map<String, Object> d = asDict(resolve(node));
        if (d == null) return;
        Object res = d.get("Resources") != null ? d.get("Resources") : inheritedRes;
        Object kids = resolve(d.get("Kids"));
        if (kids instanceof List) {
            for (Object k : (List<?>) kids) walk(k, res, depth + 1, seen, pages);
        } else {
            pages.add(new Object[]{d, res});
        }
    }

    private byte[] contents(Object c) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        Object r = resolve(c);
        ArrayList<Object> l = new ArrayList<Object>();
        if (r instanceof List) l.addAll((List<?>) r); else l.add(r);
        for (Object x : l) {
            Object s = resolve(x);
            if (s instanceof StreamObj) {
                byte[] d = decode((StreamObj) s);
                o.write(d, 0, d.length);
                o.write('\n');
            }
        }
        return o.toByteArray();
    }

    private byte[] decode(StreamObj so) {
        Object f = resolve(so.dict.get("Filter"));
        ArrayList<String> filters = new ArrayList<String>();
        if (f instanceof Name) filters.add(((Name) f).s);
        else if (f instanceof List) for (Object x : (List<?>) f) { Object y = resolve(x); if (y instanceof Name) filters.add(((Name) y).s); }
        byte[] d = new byte[so.len];
        System.arraycopy(data, so.start, d, 0, so.len);
        for (String name : filters) {
            if (name.equals("FlateDecode") || name.equals("Fl")) d = inflate(d);
            else if (name.equals("ASCII85Decode") || name.equals("A85")) d = ascii85(d);
            else if (name.equals("ASCIIHexDecode") || name.equals("AHx")) d = new P(d, 0, d.length).hex();
            else return new byte[0]; // unsupported filter (images etc.)
        }
        return d;
    }

    private static byte[] ascii85(byte[] in) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(in.length);
        long acc = 0; int cnt = 0;
        for (int i = 0; i < in.length; i++) {
            int c = in[i] & 0xff;
            if (c == '~') break;
            if (P.ws(c)) continue;
            if (c == 'z' && cnt == 0) { o.write(0); o.write(0); o.write(0); o.write(0); continue; }
            if (c < '!' || c > 'u') continue;
            acc = acc * 85 + (c - '!');
            if (++cnt == 5) {
                o.write((int) (acc >> 24) & 0xff); o.write((int) (acc >> 16) & 0xff); o.write((int) (acc >> 8) & 0xff); o.write((int) acc & 0xff);
                acc = 0; cnt = 0;
            }
        }
        if (cnt > 1) {
            for (int k = cnt; k < 5; k++) acc = acc * 85 + 84;
            for (int k = 0; k < cnt - 1; k++) o.write((int) (acc >> (24 - 8 * k)) & 0xff);
        }
        return o.toByteArray();
    }

    private static byte[] inflate(byte[] in) {
        Inflater inf = new Inflater();
        inf.setInput(in);
        ByteArrayOutputStream o = new ByteArrayOutputStream(in.length * 3 + 64);
        byte[] buf = new byte[8192];
        try {
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                o.write(buf, 0, n);
                if (o.size() > 64 * 1024 * 1024) break;
            }
        } catch (Exception e) { /* return partial */ }
        inf.end();
        return o.toByteArray();
    }

    // ---------- fonts ----------
    private FontInfo font(Map<String, Object> res, String name) {
        if (res == null) return null;
        Map<String, Object> fd = asDict(resolve(res.get("Font")));
        if (fd == null) return null;
        Object ref = fd.get(name);
        if (ref == null) return null;
        Object key = ref instanceof Ref ? (Object) Integer.valueOf(((Ref) ref).n) : ref;
        FontInfo fi = fonts.get(key);
        if (fi != null) return fi;
        fi = new FontInfo();
        fonts.put(key, fi);
        Map<String, Object> d = asDict(resolve(ref));
        if (d == null) return fi;
        fi.twoByte = isName(d.get("Subtype"), "Type0");
        Object tu = resolve(d.get("ToUnicode"));
        if (tu instanceof StreamObj) {
            try { parseCMap(decode((StreamObj) tu), fi); } catch (Exception e) { /* ignore */ }
        }
        Object enc = resolve(d.get("Encoding"));
        if (enc instanceof Map) {
            Object df = resolve(((Map<?, ?>) enc).get("Differences"));
            if (df instanceof List) {
                fi.diff = new String[256];
                int code = 0;
                for (Object x : (List<?>) df) {
                    if (x instanceof Double) code = ((Double) x).intValue();
                    else if (x instanceof Name) {
                        if (code >= 0 && code < 256) fi.diff[code] = glyph(((Name) x).s);
                        code++;
                    }
                }
            }
        }
        return fi;
    }

    private static final HashMap<String, String> GLYPHS = new HashMap<String, String>();
    static {
        String[] g = {"space", " ", "exclam", "!", "quotedbl", "\"", "numbersign", "#", "dollar", "$", "percent", "%",
                "ampersand", "&", "quotesingle", "'", "quoteright", "’", "quoteleft", "‘", "parenleft", "(",
                "parenright", ")", "asterisk", "*", "plus", "+", "comma", ",", "hyphen", "-", "minus", "-", "period", ".",
                "slash", "/", "zero", "0", "one", "1", "two", "2", "three", "3", "four", "4", "five", "5", "six", "6",
                "seven", "7", "eight", "8", "nine", "9", "colon", ":", "semicolon", ";", "less", "<", "equal", "=",
                "greater", ">", "question", "?", "at", "@", "bracketleft", "[", "backslash", "\\", "bracketright", "]",
                "underscore", "_", "braceleft", "{", "bar", "|", "braceright", "}", "asciitilde", "~",
                "quotedblleft", "“", "quotedblright", "”", "endash", "–", "emdash", "—",
                "bullet", "•", "fi", "fi", "fl", "fl", "ff", "ff", "ffi", "ffi", "ffl", "ffl", "ellipsis", "...",
                "degree", "°", "multiply", "×", "mu", "µ", "nbspace", " ", "periodcentered", "·"};
        for (int i = 0; i + 1 < g.length; i += 2) GLYPHS.put(g[i], g[i + 1]);
    }

    private static String glyph(String n) {
        if (n.length() == 1) return n;
        String s = GLYPHS.get(n);
        if (s != null) return s;
        if (n.startsWith("uni") && n.length() >= 7) {
            try { return String.valueOf((char) Integer.parseInt(n.substring(3, 7), 16)); } catch (Exception e) { /* fall */ }
        }
        return null;
    }

    private static int code(byte[] b) { int v = 0; for (byte x : b) v = (v << 8) | (x & 0xff); return v; }
    private static String u16(byte[] b) { return new String(b, Charset.forName("UTF-16BE")); }

    private static void parseCMap(byte[] d, FontInfo fi) {
        fi.toUni = new HashMap<Integer, String>();
        P p = new P(d, 0, d.length);
        while (true) {
            Object o = p.parse();
            if (o == EOF) break;
            if (!(o instanceof Op)) continue;
            String s = ((Op) o).s;
            if (s.equals("begincodespacerange")) {
                Object a = p.parse();
                if (a instanceof byte[]) fi.codeLen = Math.max(fi.codeLen, ((byte[]) a).length);
            } else if (s.equals("beginbfchar")) {
                while (true) {
                    Object a = p.parse();
                    if (!(a instanceof byte[])) break;
                    Object b = p.parse();
                    if (!(b instanceof byte[])) break;
                    if (fi.codeLen == 0) fi.codeLen = ((byte[]) a).length;
                    fi.toUni.put(code((byte[]) a), u16((byte[]) b));
                }
            } else if (s.equals("beginbfrange")) {
                while (true) {
                    Object a = p.parse();
                    if (!(a instanceof byte[])) break;
                    Object b = p.parse();
                    if (!(b instanceof byte[])) break;
                    Object c = p.parse();
                    int lo = code((byte[]) a), hi = code((byte[]) b);
                    if (fi.codeLen == 0) fi.codeLen = ((byte[]) a).length;
                    if (hi - lo > 65535 || hi < lo) continue;
                    if (c instanceof byte[]) {
                        String base = u16((byte[]) c);
                        if (base.length() == 0) continue;
                        for (int k = lo; k <= hi; k++) {
                            String pre = base.substring(0, base.length() - 1);
                            fi.toUni.put(k, pre + (char) (base.charAt(base.length() - 1) + (k - lo)));
                        }
                    } else if (c instanceof List) {
                        int k = lo;
                        for (Object x : (List<?>) c) { if (x instanceof byte[]) fi.toUni.put(k, u16((byte[]) x)); k++; }
                    } else break;
                }
            }
        }
    }

    private String decodeStr(byte[] s, FontInfo f) {
        StringBuilder sb = new StringBuilder(s.length);
        if (f != null && f.toUni != null && !f.toUni.isEmpty()) {
            int cl = f.codeLen > 0 ? f.codeLen : (f.twoByte ? 2 : 1);
            if (cl > 2) cl = 2;
            for (int i = 0; i + cl <= s.length; i += cl) {
                int c = cl == 2 ? ((s[i] & 0xff) << 8) | (s[i + 1] & 0xff) : (s[i] & 0xff);
                String u = f.toUni.get(c);
                if (u != null) sb.append(u);
                else if (cl == 1) {
                    if (f.diff != null && f.diff[c] != null) sb.append(f.diff[c]); else sb.append(CP1252[c]);
                }
            }
            return sb.toString();
        }
        if (f != null && f.twoByte) return "";
        for (byte x : s) {
            int c = x & 0xff;
            if (f != null && f.diff != null && f.diff[c] != null) sb.append(f.diff[c]);
            else if (c >= 32 || c == 9) sb.append(CP1252[c]);
        }
        return sb.toString();
    }

    // ---------- content stream ----------
    private boolean first = true;
    private double lastY, lastEndX, lastEs;

    private void interpret(byte[] d, Map<String, Object> res, int depth) {
        P p = new P(d, 0, d.length);
        ArrayList<Object> st = new ArrayList<Object>();
        FontInfo f = null;
        double size = 10, leading = 0;
        double sx = 1, sy = 1, lineX = 0, lineY = 0, x = 0, y = 0;
        while (true) {
            Object o = p.parse();
            if (o == EOF) break;
            if (!(o instanceof Op)) { st.add(o); if (st.size() > 64) st.remove(0); continue; }
            String op = ((Op) o).s;
            int n = st.size();
            if (op.equals("BT")) { sx = 1; sy = 1; lineX = 0; lineY = 0; x = 0; y = 0; }
            else if (op.equals("Tf") && n >= 2) {
                if (st.get(n - 2) instanceof Name) f = font(res, ((Name) st.get(n - 2)).s);
                size = Math.abs(num(st.get(n - 1)));
                if (size == 0) size = 10;
            } else if (op.equals("TL") && n >= 1) leading = num(st.get(n - 1));
            else if ((op.equals("Td") || op.equals("TD")) && n >= 2) {
                double tx = num(st.get(n - 2)), ty = num(st.get(n - 1));
                if (op.equals("TD")) leading = -ty;
                lineX += tx * sx; lineY += ty * sy; x = lineX; y = lineY;
            } else if (op.equals("T*")) { lineY -= leading * sy; x = lineX; y = lineY; }
            else if (op.equals("Tm") && n >= 6) {
                double a = num(st.get(n - 6)), b = num(st.get(n - 5)), c = num(st.get(n - 4)), dd = num(st.get(n - 3));
                sx = Math.hypot(a, b); sy = Math.hypot(c, dd);
                if (sx == 0) sx = 1;
                if (sy == 0) sy = 1;
                lineX = num(st.get(n - 2)); lineY = num(st.get(n - 1)); x = lineX; y = lineY;
            } else if (op.equals("Tj") && n >= 1 && st.get(n - 1) instanceof byte[]) {
                x = show(decodeStr((byte[]) st.get(n - 1), f), x, y, size * sy);
            } else if ((op.equals("'") || op.equals("\"")) && n >= 1 && st.get(n - 1) instanceof byte[]) {
                lineY -= leading * sy; x = lineX; y = lineY;
                x = show(decodeStr((byte[]) st.get(n - 1), f), x, y, size * sy);
            } else if (op.equals("TJ") && n >= 1 && st.get(n - 1) instanceof List) {
                StringBuilder sb = new StringBuilder();
                for (Object e : (List<?>) st.get(n - 1)) {
                    if (e instanceof byte[]) sb.append(decodeStr((byte[]) e, f));
                    else if (e instanceof Double && (Double) e < -180) {
                        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') sb.append(' ');
                    }
                }
                x = show(sb.toString(), x, y, size * sy);
            } else if (op.equals("Do") && n >= 1 && st.get(n - 1) instanceof Name && depth < 4 && res != null) {
                Map<String, Object> xo = asDict(resolve(res.get("XObject")));
                if (xo != null) {
                    Object s = resolve(xo.get(((Name) st.get(n - 1)).s));
                    if (s instanceof StreamObj && isName(((StreamObj) s).dict.get("Subtype"), "Form")) {
                        Map<String, Object> r2 = asDict(resolve(((StreamObj) s).dict.get("Resources")));
                        interpret(decode((StreamObj) s), r2 != null ? r2 : res, depth + 1);
                    }
                }
            } else if (op.equals("BI")) {
                // skip inline image data
                int i = p.p;
                while (i + 2 < d.length) {
                    if (P.ws(d[i] & 0xff) && d[i + 1] == 'E' && d[i + 2] == 'I' && (i + 3 >= d.length || P.ws(d[i + 3] & 0xff))) { i += 3; break; }
                    i++;
                }
                p.p = Math.min(i, d.length);
            }
            st.clear();
        }
    }

    private double show(String s, double x, double y, double es) {
        if (s.length() == 0) return x;
        if (es <= 0) es = 10;
        if (!first) {
            double dy = y - lastY;
            double ref = Math.max(es, lastEs);
            if (Math.abs(dy) > 0.6 * ref) {
                if (dy > 1.8 * ref || dy < -1.8 * ref) out.append("\n\n"); else out.append('\n');
            } else if (x > lastEndX + 0.25 * es || x < lastEndX - 2 * es) {
                int L = out.length();
                if (L > 0 && out.charAt(L - 1) != ' ' && out.charAt(L - 1) != '\n' && s.charAt(0) != ' ') out.append(' ');
            }
        }
        out.append(s);
        first = false;
        lastY = y; lastEs = es;
        lastEndX = x + s.length() * 0.5 * es;
        return lastEndX;
    }

    /** Join hard-wrapped PDF lines into paragraphs so the text can be re-wrapped for a narrow display. */
    static String reflow(String raw) {
        String[] lines = raw.split("\n", -1);
        int max = 0;
        for (String l : lines) max = Math.max(max, l.trim().length());
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.length() == 0) {
                int L = sb.length();
                if (L > 0 && !(L >= 2 && sb.charAt(L - 1) == '\n' && sb.charAt(L - 2) == '\n')) {
                    if (sb.charAt(L - 1) == ' ') sb.setLength(L - 1);
                    sb.append(sb.charAt(sb.length() - 1) == '\n' ? "\n" : "\n\n");
                }
                continue;
            }
            sb.append(l);
            String next = i + 1 < lines.length ? lines[i + 1].trim() : "";
            if (next.length() == 0) continue;
            if (l.length() < 0.6 * max) sb.append('\n');
            else if (l.endsWith("-") && Character.isLowerCase(next.charAt(0)) && l.length() > 1 && Character.isLetter(l.charAt(l.length() - 2)))
                sb.setLength(sb.length() - 1);
            else sb.append(' ');
        }
        return sb.toString().trim();
    }
}
