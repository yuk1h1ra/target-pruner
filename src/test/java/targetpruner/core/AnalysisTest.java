package targetpruner.core;

import org.junit.jupiter.api.Test;
import targetpruner.model.Capture;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AnalysisTest {
    private static final Analysis DEFAULT = new Analysis(Rules.defaults(), Map.of());
    private static final String JSON = "application/json";

    @Test
    void selectsInPriorityOrderAndUsesConfiguredPathNote() {
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            assertTrue(DEFAULT.select(request(method, "/logo.png", "", ""), "IMAGE_PNG").selected(), method);
        }
        for (String method : List.of("OPTIONS", "HEAD", "CONNECT", "TRACE")) {
            assertFalse(DEFAULT.select(request(method, "/42?id=1", "", ""), null).selected(), method);
        }
        for (String path : List.of("/", "/logo.png", "/?v=1", "/?_=1", "/?UTM_campaign=shop")) {
            assertFalse(DEFAULT.select(get(path), null).selected(), path);
        }
        assertFalse(DEFAULT.select(RequestData.from(new Capture.Request(0, false, "example.test", 80, false,
                "POST", "http://example.test/42", new byte[0])), null).selected());
        assertTrue(DEFAULT.select(get("/report.png?id=42"), "IMAGE_PNG").selected());
        assertFalse(DEFAULT.select(get("/image/42"), "IMAGE_PNG").selected());
        assertTrue(DEFAULT.select(request("PROPFIND", "/42", "", ""), "HTML").selected());
        var rules = DEFAULT.rules();
        var custom = new Analysis(new Rules("custom note", rules.ignoredNames(), rules.ignoredPrefixes(),
                rules.staticExtensions(), rules.staticMimeTypes(), rules.freeInputNames(), rules.jsonActionKeys()), Map.of());
        assertEquals("custom note", custom.select(get("/orders/42"), null).note());
    }

    @Test
    void normalizesPathIdsAndPreservesSegmentAndTrailingSlashBoundaries() {
        for (String id : List.of("123", "6dccd75c-50eb-4fc5-a42f-0ece15dbdd0c", "a123456789abcdef", "shortened-token_ab12")) {
            assertEquals(key(get("/users/124/orders")), key(get("/users/" + id + ";jsessionid=abc/orders")), id);
        }
        assertNotEquals(key(get("/v2")), key(get("/v3")));
        assertNotEquals(key(get("/users/1/")), key(get("/users/2")));
        assertNotEquals(key(get("/a%2Fb")), key(get("/a/b")));
        assertNotEquals(key(get("/a+b")), key(get("/a%20b")));
        assertNotEquals(key(get("/users/%7Bid%7D")), key(get("/users/13")));
    }

    @Test
    void queryAndFormUseParameterNamesAndSortedActionValues() {
        assertEquals(key(get("/?q=shoes&a[]=1&a[]=2")), key(get("/?a[]=3&q=bag&utm_source=test")));
        assertEquals(key(get("/?keyword=hat&email=example")), key(get("/?email=another&keyword=shirt")));
        assertEquals(key(get("/?action=add&action=remove")), key(get("/?action=remove&action=add&action=add")));
        assertNotEquals(key(get("/?action=add")), key(get("/?action=remove")));
        assertNotEquals(key(get("/?flag=true")), key(get("/?flag=false")));
        assertNotEquals(key(get("/?x%26admin=true")), key(get("/?x&admin=true")));
        assertEquals(key(get("/?x=%QZ")), key(get("/?x=%QQ")));
        String mime = "application/x-www-form-urlencoded; charset=UTF-8";
        assertEquals(key(request("POST", "/", mime, "id=1&action=add")), key(request("POST", "/", mime, "action=add&id=2")));
    }

    @Test
    void multipartIgnoresBoundaryFileContentsAndFilenameButKeepsFileType() {
        assertEquals(key(multipart("a", "; filename=abc.txt", "one")), key(multipart("b", "; filename=xyz.txt", "two")));
        assertNotEquals(key(multipart("a", "; filename=abc.txt", "one")), key(multipart("a", "", "one")));
    }

    @Test
    void jsonUsesLeafPathsAndOnlyConfiguredActionNames() {
        assertEquals(json("{\"items\":[{\"id\":1,\"name\":\"shoe\"}],\"action\":\"add\"}"),
                json("{\"action\":\"add\",\"items\":[{\"id\":2,\"name\":\"bag\"},{\"id\":3}]}"));
        assertNotEquals(json("{\"action\":\"add\"}"), json("{\"action\":\"remove\"}"));
        assertEquals(json("[{\"a\":1},{\"b\":2} ]"), json("[{\"a\":12,\"b\":20}]"));
        assertNotEquals(json("{\"a.b\":1}"), json("{\"a\":{\"b\":1}}"));
        assertNotEquals(json("{\"a\":1,}"), json("{\"a\":2,}"));
    }

    @Test
    void graphqlUsesNamesForRequestsAndBatchesAndIgnoresVariables() {
        assertEquals(json("{\"query\":\"# foo\\nquery Cart { cart }\",\"variables\":{\"id\":1}}"),
                json("{\"query\":\"query Cart { cart }\",\"operationName\":\"Cart\",\"variables\":{\"id\":2}}"));
        assertEquals(json("{\"query\":\"{ alias: cart }\"}"), json("{\"query\":\"query { cart }\"}"));
        assertNotEquals(json("{\"query\":\"{ cart }\"}"), json("{\"query\":\"mutation { cart }\"}"));
        assertEquals(json("[{\"query\":\"query A {a}\"},{\"query\":\"query B {b}\"}]"),
                json("[{\"query\":\"query B {b}\"},{\"query\":\"query A {a}\"}]"));
        assertEquals(key(get("/graphql?query=query+A%7Ba%7D&variables=one")),
                key(get("/graphql?query=query+A%7Ba%7D&operationName=A&variables=two")));
    }

    @Test
    void unknownBodyRequiresIdenticalBytesAndExclusionKeepsRowsSeparate() {
        var first = request("POST", "/", "application/xml", "<x>1</x>");
        assertEquals(key(first), key(request("POST", "/", "application/xml", "<x>1</x>")));
        assertNotEquals(key(first), key(request("POST", "/", "application/xml", "<x>2</x>")));
        assertNotEquals(key(first), DEFAULT.duplicateKey(first, "id-1"));
        assertNotEquals(DEFAULT.duplicateKey(first, "id-1"), DEFAULT.duplicateKey(first, "id-2"));
    }

    @Test
    void appliesHostScopedPathAndParameterOverridesAndSelectsRepresentativesByManualRank() {
        Analysis overridden = new Analysis(DEFAULT.rules(), Map.of(
                new Rules.OverrideKey(Rules.Kind.SEGMENT, "EXAMPLE.TEST", "[[\"\"],[\"orders\"]]"), Rules.Decision.LITERAL,
                new Rules.OverrideKey(Rules.Kind.PARAM, "example.test", "q"), Rules.Decision.ACTION,
                new Rules.OverrideKey(Rules.Kind.PARAM, "example.test", "$.action"), Rules.Decision.LITERAL));
        assertFalse(overridden.select(get("/orders/42"), null).selected());
        assertNotEquals(overridden.duplicateKey(get("/?q=one"), null), overridden.duplicateKey(get("/?q=two"), null));
        assertEquals(overridden.duplicateKey(request("POST", "/", JSON, "{\"action\":\"add\"}"), null),
                overridden.duplicateKey(request("POST", "/", JSON, "{\"action\":\"remove\"}"), null));
        var rows = List.of(new OutputSelector.Row("first", 4000, 1, true, "BURP", "group"),
                new OutputSelector.Row("second", 1000, 2, true, "BURP", "group"),
                new OutputSelector.Row("unselected", 0, 3, false, "BURP", "group"),
                new OutputSelector.Row("browser", 500, 4, true, "BROWSER", "group"),
                new OutputSelector.Row("third", 3000, 5, true, "BOTH", "another"));
        assertEquals(List.of("second", "third"), OutputSelector.representatives(rows, false).stream().map(OutputSelector.Row::id).toList());
        assertEquals(List.of("browser", "third"), OutputSelector.representatives(rows, true).stream().map(OutputSelector.Row::id).toList());
    }

    private static RequestData get(String path) {
        return request("GET", path, "", "");
    }

    private static RequestData request(String method, String path, String mime, String body) {
        String raw = method + " " + path + " HTTP/1.1\r\nContent-Type: " + mime + "\r\n\r\n" + body;
        return RequestData.from(new Capture.Request(0, true, "example.test", 80, false,
                method, "http://example.test" + path, raw.getBytes(StandardCharsets.UTF_8)));
    }

    private static RequestData multipart(String boundary, String filename, String body) {
        return request("POST", "/", "multipart/form-data; boundary=\"" + boundary + "\"",
                "--" + boundary + "\r\nContent-Disposition: form-data; name=attachment" + filename
                        + "\r\n\r\n" + body + "\r\n--" + boundary + "--\r\n");
    }

    private static String json(String body) {
        return key(request("POST", "/", JSON, body));
    }

    private static String key(RequestData request) {
        return DEFAULT.duplicateKey(request, null);
    }
}
