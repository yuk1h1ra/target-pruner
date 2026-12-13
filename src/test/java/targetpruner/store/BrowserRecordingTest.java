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
