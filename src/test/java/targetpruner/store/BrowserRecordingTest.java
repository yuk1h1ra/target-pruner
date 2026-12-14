package targetpruner.store;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import targetpruner.capture.BrowserBridge;
import targetpruner.core.BrowserRoutes;
import targetpruner.model.Capture;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BrowserRecordingTest {
    @TempDir Path directory;

    @Test
    void preservesManualEditsAndAutomaticAssociationsAcrossLateResponseAndReopen() throws Exception {
        Path path = directory.resolve("recording.tpcase");
        String url = "http://shop.test/api?id=42";
        var request = new Capture.Request(2020, true, "shop.test", 80, false, "GET", url, new byte[0]);
        try (var store = CaseStore.create(path, "recording", 1000)) {
            store.write(List.of(request), 2030);
            var analysis = store.analysis();
            var first = store.record(batch("""
                    {"seq":1,"time":1000,"type":"navigation","event":"committed","transitionType":"typed",
                     "tabId":1,"url":"http://shop.test/"}
                    """, """
                    {"seq":3,"time":2010,"type":"request","tabId":1,"requestId":"r","requestType":"xmlhttprequest",
                     "url":"http://shop.test/api?id=42","method":"GET"}
                    """), analysis, 2100, u -> true);
            assertEquals(1, first.receipt().ackSeq());
            assertEquals("TOP", store.snapshot(analysis).rows().get(0).transition());
            store.edit(request.id(), CaseRows.Edit.TRANSITION, "TOP > Manual", analysis);
            store.edit(request.id(), CaseRows.Edit.NOTE, "Keep", analysis);
            var later = store.record(batch("""
                    {"seq":2,"time":2000,"type":"action","tabId":1,"label":"Automatic","pageUrl":"http://shop.test/"}
                    """), analysis, 5000, u -> true);
            assertEquals(3, later.receipt().ackSeq());
            store.write(List.of(new Capture.Response(request.id(), 10_000, 200, "JSON", new byte[]{1})), 10_000);
        }
        try (var store = CaseStore.open(path)) {
            var analysis = store.analysis();
            var row = store.snapshot(analysis).rows().get(0);
            assertEquals("BOTH", row.source());
            assertEquals("TOP > Manual", row.transition());
            assertFalse(row.needsReview());
            assertEquals("Keep", row.note());
            assertArrayEquals(new byte[]{1}, store.detail(request.id(), analysis).response());
            store.edit(request.id(), CaseRows.Edit.TRANSITION, null, analysis);
            assertEquals("TOP > Automatic", store.snapshot(analysis).rows().get(0).transition());
        }
    }

    @Test
    void marksRepeatedDuplicateKeysAsNeedingReviewForBurpAndBrowserOnlyRows() throws Exception {
        Path path = directory.resolve("repeated.tpcase");
        var view = new Capture.Request(1003, true, "shop.test", 80, false, "GET", "http://shop.test/cart/view", new byte[0]);
        var first = new Capture.Request(2003, true, "shop.test", 80, false, "GET", "http://shop.test/cart/count?poll=1",
                new byte[0]);
        var second = new Capture.Request(3003, true, "shop.test", 80, false, "GET", "http://shop.test/cart/count?poll=2",
                new byte[0]);
        try (var store = CaseStore.create(path, "recording", 1000)) {
            store.write(List.of(view, first, second), 3010);
            var analysis = store.analysis();
            store.record(batch("""
                    {"seq":1,"time":100,"type":"navigation","event":"committed","transitionType":"typed",
                     "tabId":1,"url":"http://shop.test/"}
                    """, """
                    {"seq":2,"time":1000,"type":"action","tabId":1,"label":"Cart view","pageUrl":"http://shop.test/"}
                    """, request(3, 1001, "/cart/view"), request(4, 2001, "/cart/count?poll=1"),
                    request(5, 3001, "/cart/count?poll=2"), request(6, 3500, "/feed?id=1"),
                    request(7, 3700, "/feed?id=2"), done(8, 3510, 6), done(9, 3710, 7),
                    request(10, 3800, "/item?id=1"), request(11, 3801, "/item?id=2"),
                    done(12, 3810, 10), done(13, 3811, 11)), analysis, 20_000, u -> true);
            var rows = store.snapshot(analysis).rows();
            var byUrl = new java.util.HashMap<String, targetpruner.model.ExchangeRow>();
            rows.forEach(row -> byUrl.put(row.url(), row));
            assertFalse(byUrl.get("http://shop.test/cart/view").needsReview());
            for (String url : List.of("http://shop.test/item?id=1", "http://shop.test/item?id=2")) {
                assertFalse(byUrl.get(url).needsReview(), url);
            }
            for (String url : List.of("http://shop.test/cart/count?poll=1", "http://shop.test/cart/count?poll=2",
                    "http://shop.test/feed?id=1", "http://shop.test/feed?id=2")) {
                assertTrue(byUrl.get(url).needsReview(), url);
                assertEquals(BrowserRecording.REPEATED, byUrl.get(url).reason(), url);
            }
            assertEquals("TOP > Cart view", byUrl.get("http://shop.test/cart/count?poll=2").transition());
        }
    }

    @Test
    void judgesTheBrowserOfflineWithThePairedBrowsersThresholdOnRealClockTimes() throws Exception {
        long start = 1_797_000_000_000L;
        for (String origin : List.of("chrome-extension://npdnkjppajogioelndjeejmibdhnkjmp",
                "moz-extension://b67f755a-a396-487b-a72a-b9048a7689a1")) {
            boolean chrome = origin.startsWith("chrome-extension://");
            Path path = directory.resolve((chrome ? "chrome" : "firefox") + "-offline.tpcase");
            try (var store = CaseStore.create(path, "offline", start)) {
                var analysis = store.analysis();
                store.setPairing(store.info().token(), origin);
                store.record(batch("""
                        {"seq":1,"time":%d,"type":"navigation","event":"committed","transitionType":"typed",
                         "tabId":1,"url":"http://shop.test/"}
                        """.formatted(start)), analysis, start + 100, u -> true);
                var unseen = new Capture.Request(start + 20_000, true, "shop.test", 80, false, "GET",
                        "http://shop.test/unseen?id=1", new byte[0]);
                store.write(List.of(unseen), start + 20_010);
                store.record(null, analysis, start + 30_500, u -> true);
                var late = new Capture.Request(start + 50_000, true, "shop.test", 80, false, "GET",
                        "http://shop.test/late?id=1", new byte[0]);
                store.write(List.of(late), start + 50_010);
                store.record(null, analysis, start + 60_500, u -> true);
                var byUrl = new java.util.HashMap<String, targetpruner.model.ExchangeRow>();
                store.snapshot(analysis).rows().forEach(row -> byUrl.put(row.url(), row));
                assertEquals("ブラウザーで見えない通信", byUrl.get("http://shop.test/unseen?id=1").reason(), origin);
                assertEquals(chrome ? "ブラウザーで見えない通信" : "ブラウザー未接続",
                        byUrl.get("http://shop.test/late?id=1").reason(), origin);
            }
        }
    }

    private static String request(long seq, long time, String path) {
        return ("{\"seq\":%d,\"time\":%d,\"type\":\"request\",\"tabId\":1,\"requestId\":\"r%d\","
                + "\"requestType\":\"xmlhttprequest\",\"url\":\"http://shop.test%s\",\"method\":\"GET\"}")
                .formatted(seq, time, seq, path);
    }

    private static String done(long seq, long time, long request) {
        return "{\"seq\":%d,\"time\":%d,\"type\":\"requestDone\",\"requestId\":\"r%d\",\"statusCode\":200}"
                .formatted(seq, time, request);
    }

    @Test
    void expiresUnmatchedSuccessfulBrowserRequestsAndDoesNotRestoreDeletedRows() throws Exception {
        Path path = directory.resolve("browser-only.tpcase");
        try (var store = CaseStore.create(path, "recording", 1000)) {
            var analysis = store.analysis();
            store.record(batch("""
                    {"seq":1,"time":2000,"type":"request","tabId":1,"requestId":"r","requestType":"xmlhttprequest",
                     "url":"http://shop.test/api?id=42","method":"GET"}
                    """, """
                    {"seq":2,"time":2010,"type":"requestDone","requestId":"r","statusCode":200}
                    """), analysis, 3000, u -> true);
            assertEquals(0, store.count());
            store.record(null, analysis, 16000, u -> true);
            var row = store.snapshot(analysis).rows().get(0);
            assertEquals("BROWSER", row.source());
            assertTrue(row.selected());
            assertNull(store.detail(row.id(), analysis).request());
            store.delete(row.id());
            store.record(null, analysis, 17000, u -> true);
            assertEquals(0, store.count());
        }
    }

    private static BrowserBridge.Batch batch(String... json) {
        var gson = new Gson();
        List<BrowserRoutes.Event> events = Arrays.stream(json).map(line -> gson.fromJson(line, BrowserRoutes.Event.class)).toList();
        return new BrowserBridge.Batch(1, "session", events);
    }
}
