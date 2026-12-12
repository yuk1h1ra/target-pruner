package targetpruner.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RouteTree {
    private RouteTree() {}

    public interface Exchange {
        long captureNo();
        long rank();
        String transition();
    }

    public static List<String> path(String transition) {
        if (transition == null) return List.of();
        return Arrays.stream(transition.split(">")).map(String::strip).filter(part -> !part.isEmpty()).toList();
    }

    public record Tree<T extends Exchange>(List<Operation<T>> roots, List<T> unresolved) {
        public List<T> ordered() {
            List<T> result = new ArrayList<>();
            Deque<Operation<T>> pending = new ArrayDeque<>();
            pushReversed(pending, roots);
            while (!pending.isEmpty()) {
                var operation = pending.pop();
                result.addAll(operation.exchanges());
                pushReversed(pending, operation.children());
            }
            result.addAll(unresolved);
            return result;
        }

        private static <T> void pushReversed(Deque<T> pending, List<T> nodes) {
            for (int index = nodes.size() - 1; index >= 0; index--) pending.push(nodes.get(index));
        }
    }

    public static final class Operation<T extends Exchange> {
        private final String label;
        private final List<T> exchanges = new ArrayList<>();
        private final Map<String, Operation<T>> children = new LinkedHashMap<>();
        private List<Operation<T>> orderedChildren;

        private Operation(String label) { this.label = label; }

        public String label() { return label; }
        public List<T> exchanges() { return List.copyOf(exchanges); }
        public List<Operation<T>> children() { return orderedChildren; }
    }

    public static <T extends Exchange> Tree<T> build(List<T> exchanges) {
        return build(exchanges, Map.of());
    }

    public static <T extends Exchange> Tree<T> build(List<T> exchanges, Map<List<String>, List<String>> siblingOrder) {
        var root = new Operation<T>("");
        List<T> unresolved = new ArrayList<>();
        exchanges.stream().sorted(Comparator.comparingLong(Exchange::captureNo)).forEach(exchange -> {
            var path = path(exchange.transition());
            if (path.isEmpty()) {
                unresolved.add(exchange);
            } else {
                var operation = root;
                for (String segment : path) operation = operation.children.computeIfAbsent(segment, Operation::new);
                operation.exchanges.add(exchange);
            }
        });
        var rank = Comparator.comparingLong(Exchange::rank).thenComparingLong(Exchange::captureNo);
        unresolved.sort(rank);
        record Branch<T extends Exchange>(Operation<T> operation, List<String> path) {}
        Deque<Branch<T>> pending = new ArrayDeque<>();
        pending.push(new Branch<>(root, List.of()));
        while (!pending.isEmpty()) {
            var branch = pending.pop();
            var operation = branch.operation();
            operation.exchanges.sort(rank);
            var children = new LinkedHashMap<>(operation.children);
            List<Operation<T>> ordered = new ArrayList<>();
            for (String name : siblingOrder.getOrDefault(branch.path(), List.of())) {
                var child = children.remove(name);
                if (child != null) ordered.add(child);
            }
            ordered.addAll(children.values());
            operation.orderedChildren = List.copyOf(ordered);
            for (var child : ordered) {
                List<String> path = new ArrayList<>(branch.path());
                path.add(child.label());
                pending.push(new Branch<>(child, path));
            }
        }
        return new Tree<>(root.children(), List.copyOf(unresolved));
    }
}
