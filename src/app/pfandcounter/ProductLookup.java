package app.pfandcounter;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Asks Open Food Facts what a barcode is called and which food group it belongs to. It never
 * decides a deposit; the categories only let the app skip the question for things that are
 * clearly not a drink (see DrinkCheck). Everything works without it — the network call runs on
 * its own thread with a short timeout, so no camera frame ever waits for it.
 *
 * Only when Open Food Facts answers "no such product" are its two sister databases asked in
 * turn — Open Beauty Facts (shampoo, toothpaste) and Open Products Facts (batteries, dish tabs);
 * see NonFoodCheck. Without internet nothing more is tried. Each answered in 0,29–0,41 s
 * (measured 25.09.2026), so all three together stay well inside the app's 3 s wait.
 *
 * Up to PARALLEL barcodes are looked up at once, so one hanging answer does not hold up the next
 * scan; the same barcode is never asked twice at once. Requests to the databases together start
 * at least MIN_GAP_MS apart (shared by every instance), about the fastest answer above: no
 * faster than one lookup after another with quick answers, as before. On top of that each
 * database gets at most BUDGET request starts per BUDGET_WINDOW_MS, and a database that answers
 * 429 or 503 is left alone for as long as it asks (see waitTurn and pause).
 */
class ProductLookup {
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 4000;
    /** Different barcodes looked up at the same time; more wait their turn. */
    static final int PARALLEL = 3;
    /** One lookup, all databases together, gives up after about this long (before: up to 3 × 8 s). */
    static final long TOTAL_DEADLINE_MS = 8000;
    /**
     * Least time between two requests, to any of the three databases. 350, not 300 (19.11.2026,
     * F-014): at 300 four starts fit exactly in one second, so scheduling jitter put a fifth into
     * the server's one-second window; 350 leaves a margin.
     */
    static final long MIN_GAP_MS = 350;
    /**
     * Request starts per database and window. Open Food Facts allows "15 req/min/IP address for
     * all read product queries" and may ban an IP that asks more (API docs, section Rate limits,
     * read 17.11.2026). Its two sister databases name no limit of their own; they get the same.
     */
    static final int BUDGET = 15;
    static final long BUDGET_WINDOW_MS = 60_000;
    /** Tests only: a shorter window, so a probe of the budget does not take minutes. */
    static volatile long windowMs = BUDGET_WINDOW_MS;
    /**
     * Added to the window: starts are counted here, the server counts arrivals, and a slow first
     * connection let the 16th arrive 29 ms inside the window after the first (probe, 17.11.2026).
     */
    static final long BUDGET_SLACK_MS = 1000;
    /**
     * Starts a name-only lookup leaves free in a window: the scan dialog (it waits about 3 s, then
     * asks without a name) must not find the budget used up by names that only decorate the list.
     */
    static final int DIALOG_RESERVE = 3;
    /** 429 or 503 without Retry-After: leave that database alone this long (17.11.2026)... */
    static final long DEFAULT_PAUSE_MS = 60_000;
    /** ...and never longer than this, whatever Retry-After says: the app is useless meanwhile. */
    static final long MAX_PAUSE_MS = 10 * 60_000;
    /** A product answer with the fields asked for is a few KB; anything bigger is not one. */
    static final int MAX_ANSWER_BYTES = 256 * 1024;
    /**
     * What of an answer is used at most: characters of a text and of a tag, tags of one list, parts
     * of a packaging. Anyone can edit an entry, and one filled up to MAX_ANSWER_BYTES kept a thread
     * busy for half a minute and the screen for seconds (25.12.2026). Far above real entries: the
     * longest among 61,000 German drinks and dairy products have 188 characters and 31 tags.
     */
    static final int MAX_TEXT = 300, MAX_TAG = 200, MAX_TAGS = 200, MAX_PARTS = 50;
    /** Answers kept per screen; a long shopping trip scans far fewer different barcodes. */
    static final int CACHE_MAX = 500;
    /** What may go into the request path: GTIN-8 to GTIN-14, digits only (ProductCode). */
    private static final Pattern CODE = Pattern.compile("[0-9]{8,14}");
    /** Tests only: sent here instead of the databases, e.g. "http://127.0.0.1:1234". */
    static volatile String testBase;
    /** The app's version name for the User-Agent, set by MainActivity (F-029, 19.11.2026: it said 1.0 in 1.2). */
    static volatile String version = "1.2";
    /**
     * "Only on this phone" (Settings, 18.11.2026): no request leaves the app. Kept here, not in the
     * callers, so no caller can get around it; shared by every instance, set by MainActivity.
     */
    private static volatile boolean phoneOnly;

    static void setPhoneOnly(boolean on) {
        phoneOnly = on;
    }

    static boolean phoneOnly() {
        return phoneOnly;
    }

    /** Where an answer came from, and the name the "Not a drink" notice gives it. */
    enum Source {
        FOOD("world.openfoodfacts.org", "Open Food Facts"),
        BEAUTY("world.openbeautyfacts.org", "Open Beauty Facts"),
        PRODUCTS("world.openproductsfacts.org", "Open Products Facts");

        final String host;
        final String label;

        Source(String host, String label) {
            this.host = host;
            this.label = label;
        }
    }

    /**
     * Inside fetch only: "the database answered: no such product", as opposed to no answer at
     * all. Never handed out (its categories are null); fetchAnywhere turns it into notFound().
     */
    private static final Info NOT_FOUND = new Info(null, null, Source.FOOD);

    interface Callback {
        void onName(String code, String name);
    }

    /** What one of the three databases knows about a barcode. */
    static class Info {
        final String name;
        final List<String> categories;
        final Source source;
        /** The product in one line (describe); null when there is nothing to read it from. */
        String summaryText;
        /** Packaging tags (material, shape, recycling of each part, then packaging_tags) and labels. */
        List<String> packaging = new ArrayList<String>();
        List<String> labels = new ArrayList<String>();
        /** Open Food Facts' product_name alone, without brand and size — what the jar rule reads. */
        String productName = "";
        /** Open Food Facts' quantity as written ("0,5 l", "6 x 330 ml"); MakerHint reads the litres. */
        String quantity = "";

        Info(String name, List<String> categories, Source source) {
            this.name = name;
            this.categories = categories;
            this.source = source;
        }

        /** Yogurt or cream in a reusable deposit glass (DairyJarCheck). */
        boolean isDepositJar() {
            return source == Source.FOOD && DairyJarCheck.isDepositJar(productName, categories, packaging, labels);
        }

        boolean clearlyNotADrink() {
            return source == Source.FOOD ? DrinkCheck.isClearlyNotADrink(categories)
                    : NonFoodCheck.isClearlyNotADrink(name, categories);
        }
    }

    /**
     * Called once on the main thread unless forgotten (C-016). info is null only when no answer came
     * (network error, timeout, deadline, unreadable or oversized answer, budget used up, database
     * paused, not a barcode of 8 to 14 digits); a later ask tries again. A barcode
     * that every database answered "no such product" for comes back as a not-found Info
     * (isNotFound), cached like any answer: no name, no categories, no summary line.
     */
    interface InfoCallback {
        void onInfo(String code, Info info);
    }

    /** Idle threads end after 30 s, so an activity rebuilt with a new instance leaves none behind. */
    private final ThreadPoolExecutor pool = newPool();
    /** Least recently used answers drop out past CACHE_MAX; main thread only. */
    private final Map<String, Info> cache = new LinkedHashMap<String, Info>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Info> eldest) {
            return size() > CACHE_MAX;
        }
    };
    /** Barcodes being looked up, with everyone waiting for them; main thread only, like cache. */
    private final Map<String, Pending> pending = new HashMap<String, Pending>();
    /** When the last request to any database started (clock()), for MIN_GAP_MS. */
    private static final Object gapLock = new Object();
    private static long lastStart;
    private static boolean started;
    /** The request budget and pause of each database (by Source.ordinal()), shared by every instance; under gapLock. */
    private static final Gate[] gates = newGates();

    /** One database's recent request starts (clock(), oldest first) and its pause. */
    private static final class Gate {
        final ArrayDeque<Long> starts = new ArrayDeque<Long>();
        boolean paused;
        long pausedUntil;
    }

    /** One barcode on its way: everyone waiting, and whether anyone waits for more than a name. */
    static final class Pending {
        final List<InfoCallback> callbacks = new ArrayList<InfoCallback>();
        /** Read on the pool thread: a lookup only names wait for gives way to the dialog's. */
        volatile boolean patient;
    }

    private static Gate[] newGates() {
        Gate[] all = new Gate[Source.values().length];
        for (int i = 0; i < all.length; i++) all[i] = new Gate();
        return all;
    }

    private static ThreadPoolExecutor newPool() {
        ThreadPoolExecutor ex = new ThreadPoolExecutor(PARALLEL, PARALLEL, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>());
        ex.allowCoreThreadTimeOut(true);
        return ex;
    }

    String cached(String code) {
        Info hit = cache.get(code);
        return hit != null ? hit.name : null;
    }

    Info cachedInfo(String code) {
        return cache.get(code);
    }

    /** A changed or deleted name invalidates the request as well as the cached answer (C-016). */
    void forget(String code) {
        cache.remove(code);
        pending.remove(code);
        String other = DepositRules.otherForm(code);
        if (other != null) {
            cache.remove(other);
            pending.remove(other);
        }
    }

    void forgetAll() {
        cache.clear();
        pending.clear();
    }

    /** True for the answer "none of the databases knows this barcode". */
    static boolean isNotFound(Info info) {
        return info != null && info.name == null && info.categories != null && info.categories.isEmpty()
                && info.summaryText == null;
    }

    /**
     * A fresh not-found answer: empty lists, never null, so the checks that read them are safe.
     * Its source is the last database asked; it is not FOOD, so no Open Food Facts rule reads it.
     */
    private static Info notFound() {
        return new Info(null, new ArrayList<String>(), Source.PRODUCTS);
    }

    /**
     * Only the name is wanted (the list entry of a known barcode): such a lookup gives up rather
     * than wait for the budget, and leaves DIALOG_RESERVE starts free; a later scan asks again.
     */
    void lookup(final String code, final Callback callback) {
        ask(code, new InfoCallback() {
            @Override public void onInfo(String forCode, Info info) {
                if (info != null && info.name != null) callback.onName(forCode, info.name);
            }
        }, false);
    }

    /** Someone waits for the answer (the scan dialog): may wait for the budget within the deadline. */
    void lookupInfo(final String code, final InfoCallback callback) {
        ask(code, callback, true);
    }

    private void ask(final String code, InfoCallback callback, boolean patient) {
        if (code == null || !CODE.matcher(code).matches()) {   // never anything else into the URL
            callback.onInfo(code, null);
            return;
        }
        Info hit = cache.get(code);
        if (hit != null) {                 // already here: answering it sends nothing
            callback.onInfo(code, hit);
            return;
        }
        if (phoneOnly) {                   // "Only on this phone": no answer, at once
            callback.onInfo(code, null);
            return;
        }
        Pending waiting = pending.get(code);
        if (waiting != null) {             // already on its way: wait for that answer
            waiting.callbacks.add(callback);
            if (patient) waiting.patient = true;
            return;
        }
        final Pending mine = new Pending();
        mine.callbacks.add(callback);
        mine.patient = patient;
        pending.put(code, mine);
        dispatch(code, mine);
    }

    // Keep the worker separate so a test can return answers in any order, offline (C-016).
    void dispatch(final String code, final Pending mine) {
        Handler main = new Handler(Looper.getMainLooper());
        pool.execute(new Runnable() {
            @Override public void run() {
                final Info info = fetchAnywhere(code, mine);
                main.post(new Runnable() {
                    @Override public void run() {
                        finish(code, mine, info);
                    }
                });
            }
        });
    }

    // The Pending instance is this request's generation. A fresh request for the same code
    // must keep its own callbacks when an older answer arrives after deletion (C-016).
    void finish(String code, Pending mine, Info info) {
        if (!pending.remove(code, mine)) return;
        if (info != null) cache.put(code, info);
        for (InfoCallback c : mine.callbacks) c.onInfo(code, info);
    }

    /**
     * Nanoseconds that also pass while the phone sleeps, as they do for the database. On
     * System.nanoTime, which stands still then, a full budget or a pause lasted beyond a break of
     * half an hour (25.12.2026).
     */
    private static long clock() {
        return SystemClock.elapsedRealtimeNanos();
    }

    private Info fetchAnywhere(String code, Pending asked) {
        long deadline = clock() + TimeUnit.MILLISECONDS.toNanos(TOTAL_DEADLINE_MS);
        Info info = fetch(Source.FOOD, code, deadline, asked);
        if (info == NOT_FOUND) info = fetch(Source.BEAUTY, code, deadline, asked);
        if (info == NOT_FOUND) info = fetch(Source.PRODUCTS, code, deadline, asked);
        return info == NOT_FOUND ? notFound() : info;
    }

    /** Milliseconds left until `deadline` (clock()), at least 0. */
    private static long left(long deadline) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(deadline - clock()));
    }

    /**
     * Waits until `source` may be asked again: MIN_GAP_MS after the last request to any database,
     * and with fewer than BUDGET starts to this one in the window before. The start it took, for
     * notSent(); null, at once, when the database asked for a pause, when that wait would pass the
     * deadline, or when a name-only lookup would eat into DIALOG_RESERVE; the caller then gives up
     * as without network.
     */
    private static Long waitTurn(Source source, long deadline, boolean patient) throws InterruptedException {
        Gate gate = gates[source.ordinal()];
        while (true) {
            long wait, at;
            boolean slot;
            synchronized (gapLock) {
                long now = clock();
                if (gate.paused && now - gate.pausedUntil < 0) return null;
                gate.paused = false;
                at = started ? Math.max(now, lastStart + TimeUnit.MILLISECONDS.toNanos(MIN_GAP_MS)) : now;
                long window = TimeUnit.MILLISECONDS.toNanos(windowMs + BUDGET_SLACK_MS);
                while (!gate.starts.isEmpty() && at - gate.starts.peekFirst() >= window) gate.starts.pollFirst();
                if (!patient && gate.starts.size() >= BUDGET - DIALOG_RESERVE) return null;
                int over = gate.starts.size() - BUDGET;
                if (over >= 0) {              // full: wait until enough old starts leave the window
                    Iterator<Long> it = gate.starts.iterator();
                    long leaving = it.next();
                    for (int i = 0; i < over; i++) leaving = it.next();
                    long free = leaving + window;
                    if (free - deadline >= 0) return null;
                    // Waits for this database's budget alone: the shared pace (lastStart) is taken only
                    // once it may really start, or the other databases would wait with it (F-015, 19.11.2026).
                    wait = free - now;
                    slot = false;
                } else {
                    if (at - deadline >= 0) return null;
                    lastStart = at;
                    started = true;
                    gate.starts.addLast(at);  // counted even if the request then fails, unless notSent()
                    wait = at - now;
                    slot = true;
                }
            }
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
            if (slot) {
                synchronized (gapLock) {      // a 429 may have come in while this one waited
                    return gate.paused && clock() - gate.pausedUntil < 0 ? null : at;
                }
            }
        }
    }

    /**
     * The request of `start` never left the phone: it costs no budget. Without this a few scans
     * without reception used it up, and the names stayed away for a minute after it was back
     * (25.12.2026). The pace (lastStart) stays.
     */
    private static void notSent(Source source, Long start) {
        synchronized (gapLock) {
            gates[source.ordinal()].starts.removeLastOccurrence(start);
        }
    }

    /** Leaves `source` alone for `ms` (a longer pause already running stays). */
    private static void pause(Source source, long ms) {
        Gate gate = gates[source.ordinal()];
        synchronized (gapLock) {
            long until = clock() + TimeUnit.MILLISECONDS.toNanos(ms);
            if (!gate.paused || until - gate.pausedUntil > 0) {
                gate.pausedUntil = until;
                gate.paused = true;
            }
        }
    }

    /**
     * How long Retry-After asks to wait, in ms: seconds or an HTTP-date (RFC 9110), DEFAULT_PAUSE_MS
     * when absent or unreadable, never more than MAX_PAUSE_MS.
     */
    static long retryAfterMs(String value, long nowMillis) {
        long ms = DEFAULT_PAUSE_MS;
        String v = value == null ? "" : value.trim();
        if (v.matches("[0-9]{1,18}")) {
            ms = Math.min(Long.parseLong(v), MAX_PAUSE_MS / 1000) * 1000;
        } else if (!v.isEmpty()) {
            try {
                SimpleDateFormat http = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
                http.setTimeZone(TimeZone.getTimeZone("GMT"));
                Date at = http.parse(v);
                if (at != null) ms = at.getTime() - nowMillis;
            } catch (Exception e) {
                ms = DEFAULT_PAUSE_MS;
            }
        }
        return Math.max(0, Math.min(MAX_PAUSE_MS, ms));
    }

    /** The product, NOT_FOUND when the database says it has none, or null when nothing came. */
    private Info fetch(Source source, String code, long deadline, Pending asked) {
        HttpURLConnection conn = null;
        Long start = null;
        try {
            start = waitTurn(source, deadline, asked.patient);
            if (start == null) return null;
            if (phoneOnly) {              // switched on while this one waited its turn
                notSent(source, start);
                return null;
            }
            String base = testBase != null ? testBase : "https://" + source.host;
            URL url = new URL(base + "/api/v2/product/" + code
                    + ".json?fields=product_name,brands,quantity,categories_tags,packagings,packaging_tags,labels_tags");
            long left = left(deadline);
            if (left <= 0) return null;
            conn = (HttpURLConnection) url.openConnection();
            // Connect and the first read share what is left, so the deadline holds for both.
            int c = (int) Math.max(1, Math.min(CONNECT_TIMEOUT_MS, left / 2));
            int r = (int) Math.max(1, Math.min(READ_TIMEOUT_MS, left - c));
            conn.setConnectTimeout(c);
            conn.setReadTimeout(r);
            conn.setRequestProperty("User-Agent", "PfandCounter/" + version + " (Android; +https://github.com/passport0819/pfand-counter)");
            conn.connect();
            if (phoneOnly) {              // connecting may take seconds, and the barcode is not out yet
                notSent(source, start);
                return null;
            }
            int status = conn.getResponseCode();
            if (status == 404) return NOT_FOUND;
            if (status == 429 || status == 503) {   // "too many" or overloaded: back off, as they ask
                long ms = retryAfterMs(conn.getHeaderField("Retry-After"), System.currentTimeMillis());
                pause(source, ms);
                Log.i(Store.TAG, source.label + " answered " + status + ": paused for " + ms / 1000 + " s");
                return null;
            }
            if (status != 200) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0) {
                if (buf.size() + n > MAX_ANSWER_BYTES) {   // cut off it would not parse anyway: say so
                    in.close();
                    Log.i(Store.TAG, source.label + " lookup failed: answer over " + MAX_ANSWER_BYTES / 1024 + " KB");
                    return null;
                }
                buf.write(chunk, 0, n);
                if (left(deadline) <= 0) {          // a trickling answer stops at the deadline
                    in.close();
                    return null;
                }
            }
            in.close();
            JSONObject root = new JSONObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
            if (root.optInt("status") != 1) return NOT_FOUND;
            JSONObject p = root.optJSONObject("product");
            if (p == null) return null;
            List<String> categories = tags(p, "categories_tags");
            // Also a page without name and categories is an answer: kept, or every scan of that
            // bottle asked for it again and used up the budget (25.12.2026).
            Info info = new Info(ProductName.compose(text(p, "brands"), text(p, "product_name"),
                    text(p, "quantity")), categories, source);
            info.summaryText = describe(p, categories);
            info.packaging = packagingTags(p);
            info.productName = text(p, "product_name");
            info.quantity = text(p, "quantity");
            info.labels = tags(p, "labels_tags");
            return info;
        } catch (InterruptedException e) {
            // Stopped while waiting its turn: keep the interrupt for the thread's owner, ask no further.
            Thread.currentThread().interrupt();
            return null;
        } catch (UnknownHostException | ConnectException | NoRouteToHostException e) { // no network
            notSent(source, start);
            Log.i(Store.TAG, source.label + " not reached: " + e.getClass().getSimpleName());
            return null;
        } catch (Exception | StackOverflowError e) { // an answer nested too deep must not end the app
            // The class name only: a message may quote the URL, and with it the barcode.
            Log.i(Store.TAG, source.label + " lookup failed: " + e.getClass().getSimpleName());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Every part's material, shape, recycling, then the tags: the order DairyJarCheck was measured
     * in (private tool on the Open Food Facts Parquet export of 27.09.2026).
     */
    static List<String> packagingTags(JSONObject p) {
        List<String> out = new ArrayList<String>();
        JSONArray parts = p.optJSONArray("packagings");
        for (String field : new String[]{"material", "shape", "recycling"}) {
            if (parts == null) break;
            for (int i = 0; i < Math.min(parts.length(), MAX_PARTS); i++) {
                JSONObject part = parts.optJSONObject(i);
                String value = part == null ? "" : text(part, field);
                if (!value.isEmpty()) out.add(value);
            }
        }
        out.addAll(tags(p, "packaging_tags"));
        return out;
    }

    /** A list of tags, at most MAX_TAGS of them. */
    private static List<String> tags(JSONObject p, String field) {
        List<String> out = new ArrayList<String>();
        JSONArray all = p.optJSONArray(field);
        if (all == null) return out;
        for (int i = 0; i < Math.min(all.length(), MAX_TAGS); i++) out.add(ProductName.cut(all.optString(i), MAX_TAG));
        return out;
    }

    /**
     * The product in one line, built exactly like the lines a private tool wrote from the Open Food
     * Facts data for the seed (26.09.2026): name — size — packaging words — category. Null without
     * a product name, because then there is nothing to read.
     */
    static String describe(JSONObject p, List<String> categories) {
        String brands = text(p, "brands");
        String brand = (brands.contains(",") ? brands.substring(0, brands.indexOf(',')) : brands).trim();
        String name = text(p, "product_name").trim();
        // Locale.ROOT: in Turkish "I" is no capital "i" (F-013, 19.11.2026).
        if (!brand.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(brand.toLowerCase(Locale.ROOT))) {
            name = (brand + " " + name).trim();
        }
        name = name.replaceAll("\\s+", " ");
        name = ProductName.cut(name, 46);
        if (name.isEmpty()) return null;
        StringBuilder line = new StringBuilder(name);
        String quantity = text(p, "quantity").trim();
        if (!quantity.isEmpty()) line.append(" — ").append(quantity);

        List<String> words = new ArrayList<String>();
        JSONArray parts = p.optJSONArray("packagings");
        if (parts != null) {
            for (int i = 0; i < Math.min(parts.length(), MAX_PARTS); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null) continue;
                for (String field : new String[]{"shape", "material", "recycling"}) {
                    String value = text(part, field);
                    if (!value.isEmpty()) words.add(tagWord(value));
                }
            }
        }
        for (String tag : tags(p, "packaging_tags")) words.add(tagWord(tag));
        List<String> seen = new ArrayList<String>();
        List<String> packaging = new ArrayList<String>();
        for (String word : words) {
            if (!seen.contains(word.toLowerCase(Locale.ROOT))) {
                seen.add(word.toLowerCase(Locale.ROOT));
                packaging.add(word);
            }
        }
        if (!packaging.isEmpty()) {
            line.append(" — ").append(join(packaging.subList(0, Math.min(8, packaging.size()))));
        }
        List<String> english = new ArrayList<String>();
        for (String c : categories) {
            if (c.startsWith("en:") && english.size() < 3) english.add(tagWord(c));
        }
        if (!english.isEmpty()) line.append(" — category: ").append(join(english));
        return line.toString();
    }

    /**
     * A text field, readable (ProductName.plain) and at most MAX_TEXT long; "" when missing or null,
     * for which Android's optString gives the word "null".
     */
    static String text(JSONObject o, String field) {
        return o.isNull(field) ? "" : ProductName.cut(ProductName.plain(o.optString(field, "")), MAX_TEXT);
    }

    /** "en:clear-glass" → "clear glass" */
    private static String tagWord(String tag) {
        int colon = tag.indexOf(':');
        return (colon >= 0 ? tag.substring(colon + 1) : tag).replace('-', ' ');
    }

    private static String join(List<String> words) {
        StringBuilder b = new StringBuilder();
        for (String w : words) {
            if (b.length() > 0) b.append(", ");
            b.append(w);
        }
        return b.toString();
    }
}
