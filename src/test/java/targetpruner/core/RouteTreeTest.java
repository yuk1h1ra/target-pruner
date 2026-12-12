package targetpruner.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RouteTreeTest {
    @Test
    void groupsPrefixesAndWalksOperationExchangesBeforeChildrenAndUnresolved() {
        var root = row("top", 9000, 3, " TOP ", "", true, false);
        var orders = row("orders", 6000, 1, "TOP > Orders", "orders", true, false);
        var details = row("details", 3000, 6, "TOP > Orders > Detail", "details", true, false);
        var search = row("search", 2000, 2, "TOP > Search", "search", true, false);
        var unresolved = row("unknown", 1000, 4, "", "unknown", true, false);
        var earlierInOperation = row("moved", 4000, 5, "TOP > Orders", "", true, false);
        var tree = RouteTree.build(List.of(unresolved, search, orders, root, details, earlierInOperation));
        assertEquals("TOP", tree.roots().get(0).label());
        assertEquals(List.of("Orders", "Search"), tree.roots().get(0).children().stream()
                .map(RouteTree.Operation::label).toList());
        assertEquals(List.of(root, earlierInOperation, orders, details, search, unresolved), tree.ordered());
    }

    @Test
    void outputUsesPreferredEligibleRowAtItsOwnTreePosition() {
        var first = row("first", 1000, 1, "TOP > Orders", "dup", true, false);
        var other = row("other", 2000, 2, "TOP > Orders", "unique", true, false);
        var preferred = row("preferred", 3000, 3, "TOP > Search", "dup", true, true);
        var disabled = row("disabled", 3000, 3, "TOP > Search", "dup", false, true);
        assertEquals(List.of(other, preferred), OutputSelector.representatives(List.of(preferred, other, first), false));
        assertEquals(List.of(first, other), OutputSelector.representatives(List.of(disabled, other, first), false));
    }

    private static OutputSelector.Row row(String id, long rank, long capture, String route, String key,
                                          boolean selected, boolean preferred) {
        return new OutputSelector.Row(id, rank, capture, selected, "BURP", key, route, preferred);
    }
}
