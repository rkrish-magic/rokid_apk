package com.rajesh.docreader;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.Random;

/** Whole UI drawn on one canvas: document shelf, text reader and PDF page-image reader. */
public class ReaderView extends View {

    private static final int SHELF = 0, LOADING = 1, TEXT = 2, IMAGE = 3, MESSAGE = 4;
    private static final int GREEN = 0xFF00FF00, DIM = 0xFF00A000;
    private static final float[] SIZES = {22f, 28f, 36f};

    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint invert = new Paint(Paint.FILTER_BITMAP_FLAG);

    private final File dir;
    private final SharedPreferences prefs;
    private final String pin;
    private final UploadServer server;

    private int mode = SHELF;
    private File[] files = new File[0];
    private int sel = 0;
    private String ip = null;
    private String message = "";
    private long lastNav = 0, lastSelect = 0;
    private boolean active = false;

    // text reader
    private File current;
    private String text = "";
    private final ArrayList<Integer> pageStarts = new ArrayList<Integer>();
    private final ArrayList<int[]> pageLines = new ArrayList<int[]>();
    private int page = 0;
    private int sizeIdx = 1;
    private int laidW = -1, laidH = -1;

    // pdf image reader
    private PdfRenderer pdf;
    private ParcelFileDescriptor pfd;
    private Bitmap bmp;
    private int pdfPage = 0, tile = 0, cols = 2, rows = 1;

    private final Runnable ticker = new Runnable() {
        public void run() {
            if (!active) return;
            if (mode == SHELF) {
                String n = findIp();
                if (n == null ? ip != null : !n.equals(ip)) { ip = n; invalidate(); }
            }
            postDelayed(this, 4000);
        }
    };

    public ReaderView(Context c) {
        super(c);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(Color.BLACK);
        File d = c.getExternalFilesDir(null);
        if (d == null) d = new File(c.getFilesDir(), "docs");
        d.mkdirs();
        dir = d;
        prefs = c.getSharedPreferences("reader", Context.MODE_PRIVATE);
        sizeIdx = Math.max(0, Math.min(SIZES.length - 1, prefs.getInt("size", 1)));
        pin = String.valueOf(1000 + new Random().nextInt(9000));
        server = new UploadServer(dir, pin, new Runnable() {
            public void run() {
                post(new Runnable() {
                    public void run() { if (mode == SHELF) refresh(); }
                });
            }
        });
        body.setColor(GREEN);
        body.setTypeface(Typeface.DEFAULT);
        small.setColor(DIM);
        small.setTextSize(18f);
        title.setColor(GREEN);
        title.setTextSize(26f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        line.setColor(DIM);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2f);
        ColorMatrix inv = new ColorMatrix(new float[]{
                0, -1, 0, 0, 0,
                0, -1, 0, 0, 255,
                0, -1, 0, 0, 0,
                0, 0, 0, 1, 0});
        invert.setColorFilter(new ColorMatrixColorFilter(inv));
        refresh();
    }

    // ---------- lifecycle ----------
    void resume() {
        active = true;
        server.start();
        ip = findIp();
        if (mode == SHELF) refresh();
        removeCallbacks(ticker);
        postDelayed(ticker, 4000);
        invalidate();
    }

    void pause() {
        active = false;
        removeCallbacks(ticker);
        savePosition();
        server.stop();
    }

    private void refresh() {
        files = UploadServer.docs(dir);
        if (sel >= files.length) sel = Math.max(0, files.length - 1);
        invalidate();
    }

    private static String findIp() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> ad = ni.getInetAddresses();
                while (ad.hasMoreElements()) {
                    InetAddress a = ad.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String name = ni.getName() == null ? "" : ni.getName();
                    if (name.startsWith("wlan")) return a.getHostAddress();
                    if (fallback == null && a.isSiteLocalAddress()) fallback = a.getHostAddress();
                }
            }
        } catch (Exception e) { /* no network */ }
        return fallback;
    }

    // ---------- input ----------
    boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
            if (mode == SHELF) return false; // let the system close the app
            if (!down) toShelf();
            return true;
        }
        int nav = 0;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                nav = 1; break;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                nav = -1; break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                nav = 2; break;
            default:
                return false;
        }
        if (down) {
            if (nav == 2) { if (e.getRepeatCount() == 0) select(); }
            else step(nav);
        }
        return true;
    }

    private float downX, downY;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); return true; }
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            float dx = e.getX() - downX, dy = e.getY() - downY;
            if (Math.abs(dx) < 30 && Math.abs(dy) < 30) select();
            else if (Math.abs(dx) > Math.abs(dy)) step(dx < 0 ? 1 : -1);
            else step(dy < 0 ? 1 : -1);
            return true;
        }
        return true;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_CLASS_POINTER) != 0 && e.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (v == 0) v = -e.getAxisValue(MotionEvent.AXIS_HSCROLL);
            if (v != 0) { step(v < 0 ? 1 : -1); return true; }
        }
        return super.onGenericMotionEvent(e);
    }

    /** dir = +1 next, -1 previous. Debounced because some touchpads send two key codes per swipe. */
    private void step(int d) {
        long now = SystemClock.uptimeMillis();
        if (now - lastNav < 120) return;
        lastNav = now;
        if (mode == SHELF) {
            if (files.length == 0) return;
            sel = Math.max(0, Math.min(files.length - 1, sel + d));
        } else if (mode == TEXT) {
            if (d > 0) {
                ensureLaidOut();
                if (page + 1 < pageStarts.size()) page++;
            } else if (page > 0) page--;
        } else if (mode == IMAGE) {
            int t = tile + d;
            if (t >= cols * rows) {
                if (pdf != null && pdfPage + 1 < pdf.getPageCount()) { pdfPage++; tile = 0; renderPdfPage(); }
            } else if (t < 0) {
                if (pdfPage > 0) { pdfPage--; renderPdfPage(); tile = cols * rows - 1; }
            } else tile = t;
        }
        invalidate();
    }

    private void select() {
        long now = SystemClock.uptimeMillis();
        if (now - lastSelect < 300) return; // a tap can arrive as both a touch and a key
        lastSelect = now;
        if (mode == SHELF) {
            if (files.length > 0) open(files[sel]);
        } else if (mode == TEXT) {
            int off = page < pageStarts.size() ? pageStarts.get(page) : 0;
            sizeIdx = (sizeIdx + 1) % SIZES.length;
            prefs.edit().putInt("size", sizeIdx).apply();
            layoutAll(off);
            invalidate();
        } else if (mode == IMAGE) {
            lastNav = 0;
            step(1);
        } else if (mode == MESSAGE) {
            toShelf();
        }
    }

    private void toShelf() {
        savePosition();
        closePdf();
        text = "";
        pageStarts.clear();
        pageLines.clear();
        current = null;
        mode = SHELF;
        refresh();
    }

    // ---------- opening ----------
    private void open(final File f) {
        mode = LOADING;
        current = f;
        invalidate();
        Thread t = new Thread(new Runnable() {
            public void run() {
                final DocLoader.Result r = DocLoader.load(f);
                post(new Runnable() {
                    public void run() {
                        if (mode != LOADING || current != f) return;
                        if (r.error != null) { message = r.error; mode = MESSAGE; }
                        else if (r.pdfAsImage) openPdfImages(f);
                        else {
                            text = r.text;
                            mode = TEXT;
                            laidW = -1;
                            layoutAll(prefs.getInt("pos:" + f.getName(), 0));
                        }
                        invalidate();
                    }
                });
            }
        }, "doc-load");
        t.setDaemon(true);
        t.start();
    }

    private void savePosition() {
        if (current == null) return;
        if (mode == TEXT && page < pageStarts.size())
            prefs.edit().putInt("pos:" + current.getName(), pageStarts.get(page)).apply();
        else if (mode == IMAGE)
            prefs.edit().putInt("pdfpage:" + current.getName(), pdfPage).apply();
    }

    // ---------- text layout ----------
    private int textTop() { return 16; }
    private int footerH() { return 34; }
    private int margin() { return 18; }

    private void ensureLaidOut() {
        if (laidW != getWidth() || laidH != getHeight()) {
            int off = page < pageStarts.size() ? pageStarts.get(page) : 0;
            layoutAll(off);
        }
    }

    /** Paginate the whole document and jump to the page containing character offset 'keep'. */
    private void layoutAll(int keep) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) { w = 480; h = 640; } else { laidW = w; laidH = h; }
        body.setTextSize(SIZES[sizeIdx]);
        float lh = body.getFontSpacing() * 1.08f;
        int maxLines = Math.max(1, (int) ((h - textTop() - footerH()) / lh));
        float width = w - 2 * margin();
        pageStarts.clear();
        int n = text.length();
        int off = 0;
        while (off < n) {
            while (off < n && text.charAt(off) == '\n') off++; // no blank lines at the top of a page
            if (off >= n) break;
            pageStarts.add(off);
            int lines = 0;
            while (lines < maxLines && off < n) { off = lineEnd(off, n, width)[1]; lines++; }
        }
        if (pageStarts.isEmpty()) pageStarts.add(0);
        page = 0;
        for (int i = 0; i < pageStarts.size(); i++) if (pageStarts.get(i) <= keep) page = i; else break;
    }

    /** Returns {end of drawn text, start of next line} for the line beginning at 'off'. */
    private int[] lineEnd(int off, int n, float width) {
        int nl = text.indexOf('\n', off);
        int segEnd = nl < 0 ? n : nl;
        if (segEnd == off) return new int[]{off, off + 1};
        int count = body.breakText(text, off, segEnd, true, width, null);
        if (count <= 0) count = 1;
        if (off + count >= segEnd) return new int[]{segEnd, nl < 0 ? n : segEnd + 1};
        int brk = off + count;
        int ws = -1;
        for (int i = brk; i > off; i--) if (text.charAt(i) == ' ') { ws = i; break; }
        if (ws > off) {
            int next = ws;
            while (next < segEnd && text.charAt(next) == ' ') next++;
            return new int[]{ws, next};
        }
        return new int[]{brk, brk};
    }

    // ---------- pdf page images ----------
    private void openPdfImages(File f) {
        try {
            pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            pdf = new PdfRenderer(pfd);
            pdfPage = Math.max(0, Math.min(pdf.getPageCount() - 1, prefs.getInt("pdfpage:" + f.getName(), 0)));
            tile = 0;
            mode = IMAGE;
            renderPdfPage();
        } catch (Throwable e) {
            closePdf();
            message = "This PDF cannot be opened (protected or damaged)";
            mode = MESSAGE;
        }
    }

    private void renderPdfPage() {
        if (pdf == null) return;
        try {
            int w = getWidth() > 0 ? getWidth() : 480;
            int h = (getHeight() > 0 ? getHeight() : 640) - footerH();
            PdfRenderer.Page p = pdf.openPage(pdfPage);
            int bw = w * 2 - 60; // two columns with a 60 px overlap
            int bh = Math.max(1, (int) ((long) bw * p.getHeight() / Math.max(1, p.getWidth())));
            if (bh > 4000) bh = 4000;
            if (bmp != null) bmp.recycle();
            bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            p.close();
            int stepY = Math.max(1, h - 40);
            rows = Math.max(1, (int) Math.ceil((bh - 40) / (double) stepY));
            cols = 2;
        } catch (Throwable e) {
            message = "Could not show this page";
            mode = MESSAGE;
        }
    }

    private void closePdf() {
        try { if (pdf != null) pdf.close(); } catch (Throwable e) { /* ignore */ }
        try { if (pfd != null) pfd.close(); } catch (Throwable e) { /* ignore */ }
        pdf = null; pfd = null;
        if (bmp != null) { bmp.recycle(); bmp = null; }
    }

    // ---------- drawing ----------
    private String fit(String s, Paint p, float w) {
        return TextUtils.ellipsize(s, new android.text.TextPaint(p), w, TextUtils.TruncateAt.MIDDLE).toString();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        int m = margin();
        if (mode == SHELF) drawShelf(c, w, h, m);
        else if (mode == LOADING) {
            c.drawText("Opening...", m, h / 2f, title);
            if (current != null) c.drawText(fit(current.getName(), small, w - 2 * m), m, h / 2f + 34, small);
        } else if (mode == MESSAGE) {
            body.setTextSize(24f);
            float y = h / 2f - 30;
            String msg = message;
            int off = 0;
            while (off < msg.length() && y < h - 60) {
                int cnt = body.breakText(msg, off, msg.length(), true, w - 2 * m, null);
                if (cnt <= 0) break;
                int end = off + cnt;
                if (end < msg.length()) { int sp = msg.lastIndexOf(' ', end); if (sp > off) end = sp + 1; }
                c.drawText(msg, off, end, m, y, body);
                off = end; y += 32;
            }
            c.drawText("Tap to go back", m, h - 16, small);
        } else if (mode == TEXT) drawText(c, w, h, m);
        else if (mode == IMAGE) drawImage(c, w, h, m);
    }

    private void drawShelf(Canvas c, int w, int h, int m) {
        float y = 40;
        c.drawText("DOC READER", m, y, title);
        y += 30;
        if (ip != null && server.isRunning()) {
            c.drawText("Upload from phone browser:", m, y, small);
            y += 26;
            body.setTextSize(22f);
            c.drawText("http://" + ip + ":" + server.port(), m, y, body);
            y += 26;
            c.drawText("PIN " + pin, m, y, body);
        } else {
            c.drawText("Connect glasses to Wi-Fi to upload", m, y, small);
            y += 26;
            c.drawText("(same network as your phone)", m, y, small);
            y += 26;
        }
        y += 14;
        c.drawLine(m, y, w - m, y, line);
        y += 10;
        float rowH = 46;
        int visible = Math.max(1, (int) ((h - y - 34) / rowH));
        if (files.length == 0) {
            c.drawText("No documents yet", m, y + 40, small);
        } else {
            int firstRow = Math.max(0, Math.min(sel - visible / 2, files.length - visible));
            body.setTextSize(24f);
            for (int i = firstRow; i < Math.min(files.length, firstRow + visible); i++) {
                float top = y + (i - firstRow) * rowH;
                if (i == sel) c.drawRect(m - 8, top + 3, w - m + 8, top + rowH - 3, line);
                Paint p = i == sel ? body : small;
                float old = p.getTextSize();
                p.setTextSize(24f);
                c.drawText(fit(files[i].getName(), p, w - 2 * m - 8), m, top + 31, p);
                p.setTextSize(old);
            }
        }
        small.setTextSize(18f);
        String hint = files.length == 0 ? "" : (sel + 1) + "/" + files.length + "   swipe: move   tap: open";
        c.drawText(hint, m, h - 12, small);
    }

    private void drawText(Canvas c, int w, int h, int m) {
        ensureLaidOut();
        body.setTextSize(SIZES[sizeIdx]);
        float lh = body.getFontSpacing() * 1.08f;
        int maxLines = Math.max(1, (int) ((h - textTop() - footerH()) / lh));
        float width = w - 2 * m;
        int n = text.length();
        int off = page < pageStarts.size() ? pageStarts.get(page) : 0;
        float y = textTop() - body.ascent();
        for (int i = 0; i < maxLines && off < n; i++) {
            int[] le = lineEnd(off, n, width);
            if (le[0] > off) c.drawText(text, off, le[0], m, y, body);
            off = le[1];
            y += lh;
        }
        int total = pageStarts.size();
        String right = (page + 1) + "/" + total;
        float rw = small.measureText(right);
        c.drawText(right, w - m - rw, h - 10, small);
        if (current != null) c.drawText(fit(current.getName(), small, w - 2 * m - rw - 16), m, h - 10, small);
    }

    private void drawImage(Canvas c, int w, int h, int m) {
        if (bmp != null) {
            int viewH = h - footerH();
            int col = tile % cols, row = tile / cols;
            int x = col == 0 ? 0 : Math.max(0, bmp.getWidth() - w);
            int stepY = Math.max(1, viewH - 40);
            int yy = Math.max(0, Math.min(row * stepY, bmp.getHeight() - viewH));
            c.save();
            c.clipRect(0, 0, w, viewH);
            c.drawBitmap(bmp, -x, -yy, invert);
            c.restore();
        }
        String right = "p" + (pdfPage + 1) + "/" + (pdf != null ? pdf.getPageCount() : 1) + "  " + (tile + 1) + "/" + (cols * rows);
        float rw = small.measureText(right);
        c.drawText(right, w - m - rw, h - 10, small);
        if (current != null) c.drawText(fit(current.getName(), small, w - 2 * m - rw - 16), m, h - 10, small);
    }
}
