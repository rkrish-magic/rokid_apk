package com.rajesh.docreader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Turns TXT / DOCX / PDF files into plain text. No Android dependencies. */
final class DocLoader {

    static final int MAX_BYTES = 60 * 1024 * 1024;

    static final class Result {
        String text;          // extracted text (may be null)
        boolean pdfAsImage;   // PDF with no extractable text: show page images instead
        String error;
    }

    static String ext(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase(java.util.Locale.US);
    }

    static Result load(File f) {
        Result r = new Result();
        try {
            String e = ext(f.getName());
            if (f.length() > MAX_BYTES) { r.error = "File is too large"; return r; }
            if (e.equals("pdf")) {
                try {
                    String t = PdfText.extract(readAll(new FileInputStream(f)));
                    int letters = 0;
                    for (int i = 0; i < t.length() && letters < 40; i++) if (Character.isLetterOrDigit(t.charAt(i))) letters++;
                    if (letters >= 40) r.text = clean(t); else r.pdfAsImage = true;
                } catch (Throwable ex) {
                    r.pdfAsImage = true;
                }
            } else if (e.equals("docx") || e.equals("docm")) {
                String xml = zipEntry(f, "word/document.xml");
                if (xml == null) r.error = "Not a valid Word file";
                else r.text = clean(docxText(xml));
            } else if (e.equals("doc")) {
                r.error = "Old .doc is not supported. Save as .docx";
            } else {
                r.text = clean(decodeText(readAll(new FileInputStream(f))));
            }
            if (r.text != null && r.text.length() == 0 && r.error == null) r.error = "Document is empty";
        } catch (Throwable ex) {
            r.error = "Cannot open: " + ex.getClass().getSimpleName();
        }
        return r;
    }

    static byte[] readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) {
                o.write(b, 0, n);
                if (o.size() > MAX_BYTES) throw new Exception("too large");
            }
            return o.toByteArray();
        } finally {
            try { in.close(); } catch (Exception e) { /* ignore */ }
        }
    }

    static String decodeText(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xff) == 0xEF && (b[1] & 0xff) == 0xBB && (b[2] & 0xff) == 0xBF)
            return new String(b, 3, b.length - 3, Charset.forName("UTF-8"));
        if (b.length >= 2 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xFE)
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        if (b.length >= 2 && (b[0] & 0xff) == 0xFE && (b[1] & 0xff) == 0xFF)
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString();
        } catch (Exception e) {
            Charset cs;
            try { cs = Charset.forName("windows-1252"); } catch (Exception e2) { cs = Charset.forName("ISO-8859-1"); }
            return new String(b, cs);
        }
    }

    static String zipEntry(File f, String name) throws Exception {
        ZipInputStream z = new ZipInputStream(new FileInputStream(f));
        try {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (e.getName().equals(name)) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] b = new byte[16384];
                    int n;
                    while ((n = z.read(b)) > 0) {
                        o.write(b, 0, n);
                        if (o.size() > MAX_BYTES) throw new Exception("too large");
                    }
                    return new String(o.toByteArray(), Charset.forName("UTF-8"));
                }
            }
        } finally {
            try { z.close(); } catch (Exception e) { /* ignore */ }
        }
        return null;
    }

    /** Pulls paragraph text out of word/document.xml. */
    static String docxText(String x) {
        StringBuilder sb = new StringBuilder(x.length() / 4);
        int i = 0, n = x.length();
        boolean inText = false;
        while (i < n) {
            char c = x.charAt(i);
            if (c == '<') {
                int e = x.indexOf('>', i);
                if (e < 0) break;
                String tag = x.substring(i + 1, e);
                String name = tag;
                int sp = name.indexOf(' ');
                if (sp >= 0) name = name.substring(0, sp);
                boolean selfClose = tag.endsWith("/");
                if (selfClose && name.endsWith("/")) name = name.substring(0, name.length() - 1);
                if (name.equals("w:t")) inText = !selfClose;
                else if (name.equals("/w:t")) inText = false;
                else if (name.equals("/w:p")) sb.append('\n');
                else if (name.equals("w:br") || name.equals("w:cr")) sb.append('\n');
                else if (name.equals("w:tab")) sb.append("    ");
                else if (name.equals("/w:tc")) sb.append("  ");
                else if (name.equals("w:noBreakHyphen")) sb.append('-');
                i = e + 1;
            } else if (inText) {
                int e = x.indexOf('<', i);
                if (e < 0) e = n;
                sb.append(unescape(x.substring(i, e)));
                i = e;
            } else i++;
        }
        return sb.toString();
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '&') {
                int e = s.indexOf(';', i);
                if (e > 0 && e - i <= 10) {
                    String ent = s.substring(i + 1, e);
                    String rep = null;
                    if (ent.equals("amp")) rep = "&";
                    else if (ent.equals("lt")) rep = "<";
                    else if (ent.equals("gt")) rep = ">";
                    else if (ent.equals("quot")) rep = "\"";
                    else if (ent.equals("apos")) rep = "'";
                    else if (ent.startsWith("#")) {
                        try {
                            int cp = ent.startsWith("#x") || ent.startsWith("#X")
                                    ? Integer.parseInt(ent.substring(2), 16) : Integer.parseInt(ent.substring(1));
                            rep = new String(Character.toChars(cp));
                        } catch (Exception ex) { /* leave */ }
                    }
                    if (rep != null) { sb.append(rep); i = e + 1; continue; }
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    /** Normalises whitespace so pagination is predictable. */
    static String clean(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        int nl = 0;
        boolean started = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') { if (i + 1 < s.length() && s.charAt(i + 1) == '\n') continue; c = '\n'; }
            if (c == '\t') { sb.append("    "); nl = 0; continue; }
            if (c == ' ') c = ' ';
            if (c == '\n') {
                if (!started) continue;
                // drop trailing spaces before the newline
                int L = sb.length();
                while (L > 0 && sb.charAt(L - 1) == ' ') L--;
                sb.setLength(L);
                if (++nl <= 2) sb.append('\n');
                continue;
            }
            if (c < 32 || c == '﻿') continue;
            nl = 0;
            started = true;
            sb.append(c);
        }
        int L = sb.length();
        while (L > 0 && (sb.charAt(L - 1) == '\n' || sb.charAt(L - 1) == ' ')) L--;
        sb.setLength(L);
        return sb.toString();
    }
}
