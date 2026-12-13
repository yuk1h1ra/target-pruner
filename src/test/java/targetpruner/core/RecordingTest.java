package targetpruner.core;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class RecordingTest {
    private static final Gson JSON = new Gson();
    private static final String TOP = "http://shop.test/";

    @Test
    void matchesByNormalizedUrlAsymmetricTimeAndBodyAndFlagsMultipleCandidates() {
        var a = new RequestMatcher.Request("a", "POST", "HTTP://SHOP.TEST:80/orders?q=1#top", 1000, "hash-A");
        var b = new RequestMatcher.Request("b", "POST", TOP + "orders?q=1", 1008, "hash-A");
        var c = new RequestMatcher.Request("c", "POST", TOP + "orders?q=1", 1020, "hash-B");
        var x = new RequestMatcher.Request("x", "POST", TOP + "orders?q=1", 998, "hash-A");
        var y = new RequestMatcher.Request("y", "POST", TOP + "orders?q=1", 1007, "hash-A");
        var z = new RequestMatcher.Request("z", "POST", TOP + "orders?q=1", 800, "hash-B");
        var outside = new RequestMatcher.Request("outside", "POST", TOP + "orders?q=1", 1521, "hash-B");
        assertEquals(List.of(new RequestMatcher.Match("b", "y", true), new RequestMatcher.Match("a", "x", true),
                        new RequestMatcher.Match("c", "z", false)),
                RequestMatcher.match(List.of(a, b, c), List.of(x, y, z, outside), 500, 3000));
        assertNotEquals(RequestMatcher.normalize(TOP + "?a=1&b=2"), RequestMatcher.normalize(TOP + "?b=2&a=1"));
    }

    @Test
    void buildsShortestPathsAndUsesTheOpenerAndBackNavigation() {
        var routes = routes(
                nav(1, 100, "/", "typed", ""),
                action(2, 1000, 1, "/", "Orders"),
                nav(3, 1050, "/orders", "link", ""),
                action(4, 4500, 1, "/orders", "Details"),
                nav(5, 4550, "/orders/41", "link", ""),
                action(6, 8000, 1, "/orders/41", "Account tab"),
                "{'seq':7,'time':8001,'type':'tabCreated','tabId':2,'sourceTabId':1}",
                request(8, 8010, 2, "/account", "main_frame"),
                "{'seq':9,'time':8050,'type':'navigation','event':'committed','tabId':2,'url':'http://shop.test/account'}",
                action(10, 12000, 2, "/account", "Keyword（Enter）"),
                request(11, 12001, 2, "/api", "xmlhttprequest"),
                nav(12, 15050, "/", "link", "'forward_back'"),
                action(13, 18500, 1, "/", "（検索アイコン）"),
                request(14, 18501, 1, "/api/search", "xmlhttprequest"),
                action(15, 22000, 1, "/", "Direct details"),
                nav(16, 22050, "/orders/42", "link", ""));
        var observations = routes.observations();
        assertEquals("TOP > Direct details > Account tab", observations.get(0).link().route());
        assertEquals("CONFIRMED", observations.get(0).link().confidence());
        assertEquals("TOP > Direct details > Account tab > Keyword（Enter）", observations.get(1).link().route());
        assertEquals("TOP > （検索アイコン）", observations.get(2).link().route());
    }

    @Test
    void keepsPageLoadsButNotSpaHistoryUpdatesAsLoadingNavigations() {
        var routes = routes(
                nav(1, 100, "/", "typed", ""),
                action(2, 1000, 1, "/", "Cart view"),
                "{'seq':3,'time':1001,'type':'navigation','event':'historyStateUpdated','tabId':1,"
                        + "'url':'http://shop.test/#/cart','transitionType':'link','transitionQualifiers':[]}",
                request(4, 1003, 1, "/cart/view", "xmlhttprequest"),
                request(5, 4003, 1, "/cart/count", "xmlhttprequest"),
                action(6, 10000, 1, "/#/cart", "Orders"),
                nav(7, 10050, "/orders", "link", ""),
                request(8, 15000, 1, "/orders/api", "xmlhttprequest"));
        var observations = routes.observations();
        assertEquals(new BrowserRoutes.Link("TOP > Cart view", "CONFIRMED", null), observations.get(0).link());
        assertEquals(new BrowserRoutes.Link("TOP > Cart view", "ESTIMATED", "操作なし（自動の通信の可能性）"),
                observations.get(1).link());
        assertEquals(new BrowserRoutes.Link("TOP > Cart view > Orders", "CONFIRMED", null), observations.get(2).link());
    }

    @Test
    void flagsRequestsWhoseDuplicateKeyRepeatsWithoutAnActionOrPageLoadInTheSameTab() {
        var routes = routes(
                nav(1, 100, "/", "typed", ""),
                action(2, 1000, 1, "/", "Cart view"),
                request(3, 1002, 1, "/cart/view", "xmlhttprequest"),
                request(4, 2002, 1, "/cart/count?poll=1", "xmlhttprequest"),
                action(5, 2500, 2, "/", "Other tab"),
                request(6, 3002, 1, "/cart/count?poll=2", "xmlhttprequest"),
                action(7, 4000, 1, "/", "Orders"),
                request(8, 4001, 1, "/cart/count?poll=3", "xmlhttprequest"),
                nav(9, 5000, "/", "reload", ""),
                request(10, 5100, 1, "/cart/count?poll=4", "xmlhttprequest"),
                request(11, 5200, -1, "/cart/count?poll=5", "xmlhttprequest"),
                request(12, 5300, -1, "/cart/count?poll=6", "xmlhttprequest"));
        var observations = routes.observations();
        var repeated = BrowserRoutes.repeated(observations, obs -> routes.dupKey(obs.request()), 100);
        var ids = observations.stream().map(obs -> obs.request().id()).toList();
        assertEquals(java.util.Set.of(ids.get(1), ids.get(2)), repeated);
        assertEquals(new BrowserRoutes.Link("TOP > Cart view", "CONFIRMED", null), observations.get(1).link());
        assertNull(observations.get(5).segment());
    }

    @Test
    void treatsRequestsStartingTogetherAsOneBurstAndFlagsOnlyRepeatsAfterAPause() {
        var routes = routes(
                nav(1, 100, "/", "typed", ""),
                action(2, 1000, 1, "/", "Product APIs"),
                request(3, 1001, 1, "/delay/2", "xmlhttprequest"),
                request(4, 1001, 1, "/delay/8", "xmlhttprequest"),
                request(5, 1101, 1, "/delay/9", "xmlhttprequest"),
                action(6, 5000, 1, "/", "Twins then poll"),
                request(7, 5001, 1, "/twin?id=1", "xmlhttprequest"),
                request(8, 5002, 1, "/twin?id=1", "xmlhttprequest"),
                request(9, 5102, 1, "/twin?id=2", "xmlhttprequest"));
        var observations = routes.observations();
        var ids = observations.stream().map(obs -> obs.request().id()).toList();
        assertEquals(java.util.Set.of(), BrowserRoutes.repeated(observations, obs -> routes.dupKey(obs.request()), 100));
        assertEquals(java.util.Set.copyOf(ids),
                BrowserRoutes.repeated(observations, obs -> routes.dupKey(obs.request()), 99));
    }

    @Test
    void reattachesAlternativeRootAndKeepsTablessAndAmbiguousRequestsForReview() {
        var routes = routes(
                nav(1, 100, "/mypage", "auto_bookmark", ""),
                request(2, 102, 1, "/auto", "xmlhttprequest"),
                action(3, 1000, 1, "/mypage", "One"),
                action(4, 1100, 1, "/mypage", "Two"),
                request(5, 1105, 1, "/api", "xmlhttprequest"),
                request(6, 1105, -1, "/worker", "xmlhttprequest"));
        assertEquals("TOP（/mypage）", routes.observations().get(0).link().route());
        assertEquals(new BrowserRoutes.Link("TOP（/mypage） > Two", "ESTIMATED", "直前に複数の操作"),
                routes.observations().get(1).link());
        assertEquals("NONE", routes.observations().get(2).link().confidence());

        var linked = routes(nav(1, 100, "/mypage", "typed", ""),
                request(2, 102, 1, "/auto", "xmlhttprequest"), nav(3, 4000, "/", "typed", ""),
                action(4, 8000, 1, "/", "My Page"), nav(5, 8010, "/mypage", "link", ""));
        assertEquals("TOP > My Page", linked.observations().get(0).link().route());
    }

    @Test
    void detectsGapsAndAcknowledgesOutOfOrderRetransmissionOrLoss() {
        var first = received("{'seq':1,'type':'reserved','time':10}");
        var fourth = received("{'seq':4,'type':'reserved','time':40}");
        assertEquals(new SequenceTracker.Receipt(1, List.of(new SequenceTracker.Range(2, 3)), List.of()),
                SequenceTracker.receipt(List.of(fourth, first, first), 200));
        assertEquals(2, SequenceTracker.receipt(List.of(fourth, first,
                received("{'seq':2,'type':'reserved','time':20}")), 200).ackSeq());
        var explicit = received("{'seq':5,'type':'gap','fromSeq':2,'toSeq':3,'timeFrom':20,'timeTo':30}");
        assertEquals(5, SequenceTracker.receipt(List.of(fourth, explicit, first), 200).ackSeq());
        var expired = SequenceTracker.receipt(List.of(first, fourth), 300_100);
        assertEquals(4, expired.ackSeq());
        assertTrue(expired.gaps().get(0).contains(25));
    }

    private static SequenceTracker.Received received(String json) {
        return new SequenceTracker.Received(JSON.fromJson(json, BrowserRoutes.Event.class), 100);
    }

    private static BrowserRoutes routes(String... events) {
        return new BrowserRoutes(IntStream.range(0, events.length)
                .mapToObj(i -> new BrowserRoutes.Recorded("session", JSON.fromJson(events[i], BrowserRoutes.Event.class)))
                .toList(), TOP, new Analysis(Rules.defaults(), java.util.Map.of()), 3000, 10000);
    }

    private static String action(long seq, long time, int tab, String page, String label) {
        return ("{'seq':%d,'time':%d,'type':'action','tabId':%d,'pageUrl':'http://shop.test%s','label':'%s'}")
                .formatted(seq, time, tab, page, label);
    }

    private static String nav(long seq, long time, String path, String transition, String qualifiers) {
        return ("{'seq':%d,'time':%d,'type':'navigation','tabId':1,'event':'committed','url':'http://shop.test%s',"
                + "'transitionType':'%s','transitionQualifiers':[%s]}").formatted(seq, time, path, transition, qualifiers);
    }

    private static String request(long seq, long time, int tab, String path, String type) {
        return ("{'seq':%d,'time':%d,'type':'request','tabId':%d,'requestId':'r%d','requestType':'%s',"
                + "'url':'http://shop.test%s','method':'GET'}").formatted(seq, time, tab, seq, type, path);
    }
}
