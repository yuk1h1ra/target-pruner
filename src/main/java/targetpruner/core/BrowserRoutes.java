package targetpruner.core;

import java.net.URI;
import java.util.*;
import java.util.function.Function;

public final class BrowserRoutes {
    public record Event(long seq, String type, long time, long tabId, long frameId, String kind, String label,
                        String labelContext, String pageUrl, String event, String url, String transitionType,
                        List<String> transitionQualifiers, String requestId, String requestType, String method,
                        String bodyDigest, Integer statusCode, boolean fromCache, String error, Long openerTabId,
                        Long sourceTabId, long fromSeq, long toSeq, long timeFrom, long timeTo) {}
    public record Recorded(String session, Event event) {}
    public record Link(String route, String confidence, String reason) {
        public Link lower(String reason) {
            return new Link(route, confidence.equals("NONE") ? "NONE" : "ESTIMATED", reason);
        }
    }
    /** {@code segment} names the tab and the run of requests with no action or page load in between (§8.3 step 5). */
    public record Observation(RequestMatcher.Request request, Event done, Link link, String segment) {}
    private record Tab(String session, long id) {}
    private record Action(long time, Node from, String name) {
        String route() { return from == null ? "" : from.route() + " > " + name; }
    }
    private record Attribution(Node node, Action action, String reason) {
        Link link() {
            return new Link(action == null ? node == null ? "" : node.route() : action.route(),
                    reason == null ? "CONFIRMED" : "ESTIMATED", reason);
        }
    }
    private static final class Node {
        private Node parent;
        private String edge;
        private final String root;
        private final boolean top;

        Node(String root, boolean top) {
            this.root = root;
            this.top = top;
        }

        int depth() {
            int depth = 0;
            for (Node node = parent; node != null; node = node.parent) depth++;
            return depth;
        }

        boolean underTop() {
            Node node = this;
            while (node.parent != null) node = node.parent;
            return node.top;
        }

        String route() {
            var labels = new ArrayDeque<String>();
            Node node = this;
            while (node.parent != null) {
                labels.addFirst(node.edge);
                node = node.parent;
            }
            labels.addFirst(node.root);
            return String.join(" > ", labels);
        }
    }

    private static final class State {
        Node node;
        Tab opener;
        Action inherited;
        Node openerNode;
        Action navigation;
        String navigationReason;
        long navigationTime;
        final List<Action> actions = new ArrayList<>();
        final List<Pending> main = new ArrayList<>();
        int segment;
    }

    private static final class Pending {
        final RequestMatcher.Request request;
        final Event event;
        final String segment;
        Attribution attribution;
        Event done;

        Pending(RequestMatcher.Request request, Event event, String segment, Attribution attribution) {
            this.request = request;
            this.event = event;
            this.segment = segment;
            this.attribution = attribution;
        }
    }

    private final Map<String, Node> pages = new HashMap<>();
    private final Map<Tab, State> tabs = new HashMap<>();
    private final Map<String, Pending> active = new HashMap<>();
    private final List<Pending> requests = new ArrayList<>();
    private final NavigableMap<Long, Action> allActions = new TreeMap<>();
    private final Analysis analysis;
    private final String topKey;
    private final long window;
    private final long navigationMax;

    public BrowserRoutes(List<Recorded> events, String topUrl, Analysis analysis, long window, long navigationMax) {
        this.analysis = analysis;
        this.topKey = key(topUrl);
        this.window = window;
        this.navigationMax = navigationMax;
        events.stream().sorted(Comparator.comparingLong((Recorded r) -> r.event.time)
                .thenComparing(Recorded::session).thenComparingLong(r -> r.event.seq)).forEach(this::accept);
    }

    public List<Observation> observations() {
        return requests.stream().map(r -> new Observation(r.request, r.done, r.event.tabId < 0
                ? new Link("", "NONE", "タブに属さない通信") : r.attribution.link(), r.segment)).toList();
    }

    /** The duplicate key of a request seen only by the browser, from its method and URL. */
    public String dupKey(RequestMatcher.Request request) {
        URI uri = URI.create(request.url());
        boolean secure = "https".equalsIgnoreCase(uri.getScheme());
        int port = uri.getPort() < 0 ? (secure ? 443 : 80) : uri.getPort();
        return analysis.classify(new targetpruner.model.Capture.Request("", 0, true, uri.getHost(), port, secure,
                request.method(), request.url(), new byte[0])).dupKey();
    }

    /**
     * Ids of the requests whose duplicate key repeats, with a pause, in one tab with no action or page load
     * in between (detailed design §8.3 step 5). Requests that start within {@code burstMs} of the previous one
     * form one burst; a group is repeated only when it has two bursts or more. Requests outside any tab are
     * left out.
     */
    public static Set<String> repeated(List<Observation> observations, Function<Observation, String> dupKey,
                                       long burstMs) {
        var groups = new HashMap<List<String>, List<RequestMatcher.Request>>();
        for (var observation : observations) {
            if (observation.segment() == null) continue;
            groups.computeIfAbsent(List.of(observation.segment(), Objects.toString(dupKey.apply(observation), "")),
                    ignored -> new ArrayList<>()).add(observation.request());
        }
        var repeated = new HashSet<String>();
        for (var group : groups.values()) {
            group.sort(Comparator.comparingLong(RequestMatcher.Request::time));
            int bursts = 1;
            for (int i = 1; i < group.size(); i++) {
                if (group.get(i).time() - group.get(i - 1).time() > burstMs) bursts++;
            }
            if (bursts > 1) group.forEach(request -> repeated.add(request.id()));
        }
        return repeated;
    }

    public Link fallback(long time) {
        var previous = allActions.floorEntry(time);
        return new Link(previous == null ? "" : previous.getValue().route(), "ESTIMATED", "ブラウザーで見えない通信");
    }

    private String key(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url);
            String normalized = RequestMatcher.normalize(url);
            var capture = new targetpruner.model.Capture.Request("", 0, true, uri.getHost(),
                    uri.getPort() < 0 ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80) : uri.getPort(),
                    "https".equalsIgnoreCase(uri.getScheme()), "GET", normalized, new byte[0]);
            String key = analysis.classify(capture).dupKey();
            String fragment = uri.getRawFragment();
            if (fragment != null && (fragment.startsWith("/") || fragment.startsWith("!/"))) {
                String path = fragment.substring(fragment.startsWith("!") ? 1 : 0);
                key += analysis.classify(new targetpruner.model.Capture.Request("", 0, true, uri.getHost(),
                        capture.port(), capture.secure(), "GET", uri.getScheme() + "://" + uri.getRawAuthority() + path,
                        new byte[0])).dupKey();
            }
            return key;
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return null;
        }
    }

    private Node arrive(String url, Node parent, String label) {
        String key = key(url);
        if (key == null) return parent;
        String path = URI.create(url).getRawPath();
        if (path.isEmpty()) path = "/";
        boolean top = topKey == null ? path.equals("/") : topKey.equals(key);
        String root = top ? "TOP" : "TOP（" + path.replace(" > ", " ＞ ") + "）";
        boolean first = !pages.containsKey(key);
        Node node = pages.computeIfAbsent(key, ignored -> new Node(root, top));
        if (!node.top && parent != null && parent != node && (node.parent == null && (first || parent.underTop())
                || node.parent != null && parent.depth() + 1 < node.depth())) {
            node.parent = parent;
            node.edge = label;
        }
        return node;
    }

    private List<Action> recent(State state, long time) {
        return state.actions.stream().filter(a -> a.time <= time && time - a.time <= window).toList();
    }

    private void accept(Recorded recorded) {
        Event e = recorded.event;
        Tab tab = new Tab(recorded.session, e.tabId);
        String requestKey = recorded.session + ":" + e.requestId;
        if ("requestDone".equals(e.type)) {
            Pending request = active.remove(requestKey);
            if (request != null) request.done = e;
            return;
        }
        if ("tabRemoved".equals(e.type)) {
            tabs.remove(tab);
            return;
        }
        State state = tabs.computeIfAbsent(tab, ignored -> new State());
        switch (e.type) {
            case "action" -> {
                if (state.node == null) state.node = arrive(e.pageUrl, null, null);
                String label = e.label.replace(" > ", " ＞ ");
                if (e.labelContext != null && !e.labelContext.isBlank()) {
                    label += "［" + e.labelContext.replace(" > ", " ＞ ") + "］";
                }
                Action action = new Action(e.time, state.node, label);
                state.actions.removeIf(a -> e.time - a.time > window);
                state.actions.add(action);
                state.segment++;
                allActions.put(e.time, action);
            }
            case "tabCreated" -> {
                Long source = e.sourceTabId == null ? e.openerTabId : e.sourceTabId;
                if (source != null) {
                    state.opener = new Tab(recorded.session, source);
                    State opener = tabs.get(state.opener);
                    if (opener != null) {
                        var recent = recent(opener, e.time);
                        state.inherited = recent.isEmpty() ? null : recent.get(recent.size() - 1);
                        state.openerNode = opener.node;
                    }
                }
            }
            case "navigation" -> navigation(state, e);
            case "request" -> {
                try {
                    RequestMatcher.normalize(e.url);
                } catch (IllegalArgumentException | NullPointerException invalid) {
                    return;
                }
                var actions = recent(state, e.time);
                Action action = actions.isEmpty() ? null : actions.get(actions.size() - 1);
                String reason = action == null ? "操作なし（自動の通信の可能性）"
                        : actions.size() > 1 ? "直前に複数の操作" : null;
                if (state.navigation != null && e.time - state.navigationTime <= navigationMax
                        && (action == null || action.time <= state.navigation.time)) {
                    action = state.navigation;
                    reason = state.navigationReason;
                }
                var request = new RequestMatcher.Request(recorded.session + ":" + e.seq, e.method, e.url, e.time, e.bodyDigest);
                String segment = e.tabId < 0 ? null : recorded.session + ":" + e.tabId + ":" + state.segment;
                var pending = new Pending(request, e, segment, new Attribution(state.node, action, reason));
                var previous = active.put(requestKey, pending);
                if (previous != null && previous.done == null) previous.done = e;
                requests.add(pending);
                if ("main_frame".equals(e.requestType)) {
                    state.main.removeIf(r -> e.time - r.event.time > navigationMax);
                    state.main.add(pending);
                }
            }
            default -> {}
        }
    }

    private void navigation(State state, Event e) {
        if (e.frameId != 0) return;
        if ("completed".equals(e.event)) {
            state.navigation = null;
            return;
        }
        if (!"committed".equals(e.event) && !"historyStateUpdated".equals(e.event)) return;
        if ("committed".equals(e.event)) state.segment++;
        var qualifiers = e.transitionQualifiers == null ? List.<String>of() : e.transitionQualifiers;
        var type = Objects.toString(e.transitionType, "");
        var actions = recent(state, e.time);
        var current = actions.isEmpty() ? null : actions.get(actions.size() - 1);
        String reason = actions.size() > 1 ? "直前に複数の操作" : null;
        boolean reset = qualifiers.contains("from_address_bar") || Set.of("typed", "generated", "keyword", "auto_bookmark").contains(type);
        boolean back = qualifiers.contains("forward_back");
        boolean redirect = qualifiers.contains("server_redirect") || qualifiers.contains("client_redirect");
        if (back || reset || type.equals("reload")) {
            current = null;
            if (!type.equals("reload") || state.node == null) state.node = arrive(e.url, null, null);
        } else if (state.opener != null && state.node == null && state.openerNode != null) {
            current = state.inherited;
            if (current == null) {
                current = new Action(e.time, state.openerNode, "（自動遷移）");
                reason = "操作なし（自動の通信の可能性）";
            }
            state.node = arrive(e.url, current.from, current.name);
        } else if (redirect && (state.navigation != null || state.main.stream().anyMatch(r -> r.attribution.action != null))) {
            if (state.navigation != null) {
                current = state.navigation;
                reason = state.navigationReason;
            } else {
                var original = state.main.stream().filter(r -> r.attribution.action != null).findFirst().orElseThrow();
                current = original.attribution.action;
                reason = original.attribution.reason;
            }
            state.node = arrive(e.url, current.from, current.name);
        } else if (state.node == null) {
            current = null;
            state.node = arrive(e.url, null, null);
        } else {
            if (current == null) {
                current = new Action(e.time, state.node, "（自動遷移）");
                reason = "操作なし（自動の通信の可能性）";
            }
            state.node = arrive(e.url, current.from, current.name);
        }
        if (current == null) reason = "操作なし（自動の通信の可能性）";
        var attribution = new Attribution(state.node, current, reason);
        for (Pending request : state.main) {
            if (e.time - request.event.time <= navigationMax) request.attribution = attribution;
        }
        state.main.clear();
        // A history update loads no document, so it opens no loading window (detailed design §8.3 step 4).
        if (!"historyStateUpdated".equals(e.event)) {
            state.navigation = current;
            state.navigationReason = reason;
            state.navigationTime = e.time;
        }
        if (back || reset || type.equals("reload")) state.actions.clear();
    }
}
