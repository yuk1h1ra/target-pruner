package targetpruner.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import targetpruner.core.Analysis;
import targetpruner.core.Rules;
import targetpruner.model.Capture;
import targetpruner.model.ExchangeRow;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CaseRowsTest {
    @TempDir Path directory;

    @Test
    void persistsSiblingOrderAndUsesItForDepthFirstOutput() throws Exception {
        Path path = directory.resolve("operation-order.tpcase");
        try (var store = CaseStore.create(path, "operations", 1)) {
            store.write(List.of(request("orders", "41", "add"), request("cart", "42", "remove"),
                    request("detail", "43", "show")), 1);
            var analysis = store.analysis();
            store.edit("orders", CaseRows.Edit.TRANSITION, "TOP > Orders", analysis);
            store.edit("cart", CaseRows.Edit.TRANSITION, "TOP > Cart", analysis);
            store.edit("detail", CaseRows.Edit.TRANSITION, "TOP > Orders > Detail", analysis);
            assertEquals(List.of("orders", "detail", "cart"),
                    store.representatives(false).stream().map(row -> row.id()).toList());
            store.reorderOperation(List.of("TOP", "Orders", "Detail"), List.of("TOP", "Cart"), false);
            assertTrue(store.snapshot(analysis).siblingOrder().isEmpty());
            store.reorderOperation(List.of("TOP", "Cart"), List.of("TOP", "Orders"), false);
            store.write(List.of(request("new", "44", "new")), 2);
            store.edit("new", CaseRows.Edit.TRANSITION, "TOP > Search", analysis);
        }
        try (var store = CaseStore.open(path)) {
            var snapshot = store.snapshot(store.analysis());
            assertEquals(Map.of(List.of("TOP"), List.of("Cart", "Orders")), snapshot.siblingOrder());
            assertEquals(List.of("cart", "orders", "detail", "new"),
                    store.representatives(false).stream().map(row -> row.id()).toList());
            assertEquals(List.of("orders", "cart", "detail", "new"), ids(store));
            assertEquals("TOP > Orders > Detail", row(store, "detail").transition());
        }
    }

    @Test
    void rowEditsOrderAndOverridesSurviveReopening() throws Exception {
        Path path = directory.resolve("m4.tpcase");
        var first = request("first", "41", "add");
        var second = request("second", "42", "add");
        var third = request("third", "41", "remove");
        byte[] response = new byte[3 * 1024 * 1024];
        response[response.length - 1] = (byte) 0xff;
        Rules.OverrideKey parameter;
        try (var store = CaseStore.create(path, "M4", 1)) {
            store.write(List.of(first, second, third), 1);
            var original = store.snapshot(store.analysis()).rows();
            assertEquals(original.get(0).group(), original.get(1).group());
            assertNotEquals(original.get(0).group(), original.get(2).group());
            store.preferRow("second", true);
            assertEquals(List.of("first", "second", "third"), ids(store));
            assertTrue(row(store, "second").preferred());
            store.edit("third", CaseRows.Edit.TRANSITION, "TOP > Orders", store.analysis());
            store.attachRow("second", List.of("TOP", "Orders"));
            assertEquals("TOP > Orders", row(store, "second").transition());
            assertFalse(row(store, "second").needsReview());
            store.reorderRow("second", "first", false);
            assertEquals(List.of("first", "third", "second"), ids(store));
            store.attachRow("first", List.of("TOP", "Orders"));
            assertEquals(List.of("third", "second", "first"), ids(store));
            store.reorderRow("second", "third", false);
            assertEquals(List.of("second", "third", "first"), ids(store));
            store.reorderRow("second", "third", true);
            assertEquals(List.of("third", "second", "first"), ids(store));
            store.reorderRow("first", "second", true);
            assertEquals(List.of("third", "second", "first"), ids(store));

            var analysis = store.analysis();
            store.edit("first", CaseRows.Edit.SELECTED, false, analysis);
            store.edit("first", CaseRows.Edit.NOTE, "確認しました\n備考の続き", analysis);
            store.edit("first", CaseRows.Edit.TRANSITION, "TOP > 注文詳細", analysis);
            store.edit("second", CaseRows.Edit.REVIEW, true, analysis);
            store.edit("second", CaseRows.Edit.EXCLUDED, true, analysis);
            assertNotEquals(row(store, "first").group(), row(store, "second").group());
            store.edit("second", CaseRows.Edit.EXCLUDED, false, analysis);
            assertEquals(row(store, "first").group(), row(store, "second").group());
            var fields = store.detail("first", analysis).fields();
            parameter = fields.stream().filter(field -> field.name().equals("action")).findFirst().orElseThrow().key();
            var segment = fields.stream().filter(field -> field.name().equals("パスの 3 段目"))
                    .findFirst().orElseThrow().key();
            var updated = new Analysis(analysis.rules(), Map.of(parameter, Rules.Decision.LITERAL, segment, Rules.Decision.LITERAL));
            store.saveRules(updated, "https://shop.mock/shop/", true, false);
            assertNotEquals(row(store, "first").group(), row(store, "second").group());
            assertEquals(row(store, "first").group(), row(store, "third").group());
            store.setting("ui.display", "saved-view");
            store.write(List.of(new Capture.Response("first", 2, 200, "IMAGE_PNG", response)), 2);
        }
        try (var reopened = CaseStore.open(path)) {
            var analysis = reopened.analysis();
            var snapshot = reopened.snapshot(analysis);
            assertEquals("saved-view", snapshot.display());
            assertEquals("https://shop.mock/shop/", snapshot.topUrl());
            assertEquals(List.of(3L, 2L, 1L), snapshot.rows().stream().map(ExchangeRow::captureNo).toList());
            var edited = row(reopened, "first");
            assertFalse(edited.selected());
            assertFalse(edited.needsReview());
            assertFalse(row(reopened, "second").needsReview());
            assertFalse(row(reopened, "third").needsReview());
            assertEquals("TOP > Orders", row(reopened, "second").transition());
            assertEquals("TOP > 注文詳細", edited.transition());
            assertEquals("確認しました\n備考の続き", edited.note());
            assertEquals(response.length, edited.length());
            assertArrayEquals(first.bytes(), reopened.detail("first", analysis).request().bytes());
            assertArrayEquals(response, reopened.detail("first", analysis).response());
            assertEquals(Rules.Decision.LITERAL, analysis.overrides().get(parameter));
            reopened.delete("second");
            reopened.write(List.of(request("next", "43", "add")), 3);
            assertEquals(4, row(reopened, "next").captureNo());
        }
    }

    private static ExchangeRow row(CaseStore store, String id) throws Exception {
        return store.snapshot(store.analysis()).rows().stream().filter(row -> row.id().equals(id)).findFirst().orElseThrow();
    }

    private static List<String> ids(CaseStore store) throws Exception {
        return store.snapshot(store.analysis()).rows().stream().map(ExchangeRow::id).toList();
    }

    private static Capture.Request request(String id, String order, String action) {
        String target = "/shop/orders/" + order + "?action=" + action;
        return new Capture.Request(id, 1, true, "shop.mock", 443, true, "GET", "https://shop.mock" + target,
                ("GET " + target + " HTTP/1.1\r\nHost: shop.mock\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }
}
