package targetpruner.capture;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BrowserBridgeTest {
    private static final String HOST = "127.0.0.1:17321";
    private static final String AUTH = "Bearer test-token";
    private static final String ORIGIN = "moz-extension://b67f755a-a396-487b-a72a-b9048a7689a1";
    private static final String OTHER = "moz-extension://62e98478-27f5-437a-9582-aa02aa2975d3";

    @Test
    void acceptsChromeExtensionOriginsAndKeepsPairingBoundToTheExactOrigin() {
        String chrome = "chrome-extension://npdnkjppajogioelndjeejmibdhnkjmp";
        var unpaired = new BrowserBridge.Credentials(new Object(), "case", "test-token", null);
        assertEquals(0, BrowserBridge.authenticate(17321, HOST, AUTH, chrome, unpaired, true));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, chrome + "/", unpaired, true));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, chrome.replace('p', 'q'), unpaired, true));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH,
                "chrome-extension://NPDNKJPPAJOGIOELNDJEEJMIBDHNKJMP", unpaired, true));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, "chrome-extension://npdnkjpp", unpaired, true));
        var paired = new BrowserBridge.Credentials(new Object(), "case", "test-token", chrome);
        assertEquals(0, BrowserBridge.authenticate(17321, HOST, AUTH, chrome, paired, false));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, ORIGIN, paired, true));
    }

    @Test
    void refusesMismatchesAndRequiresThePairedOriginOutsideInitialPairing() {
        var credentials = new BrowserBridge.Credentials(new Object(), "case", "test-token", ORIGIN);
        assertEquals(421, BrowserBridge.authenticate(17321, "localhost:17321", AUTH, ORIGIN, credentials, false));
        assertEquals(401, BrowserBridge.authenticate(17321, HOST, "Bearer wrong", ORIGIN, credentials, false));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, null, credentials, false));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, OTHER, credentials, true));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, "https://shop.test", credentials, true));
        assertEquals(409, BrowserBridge.authenticate(17321, HOST, AUTH, ORIGIN, null, true));
        assertEquals(0, BrowserBridge.authenticate(17321, HOST, AUTH, ORIGIN, credentials, false));
        var unpaired = new BrowserBridge.Credentials(new Object(), "case", "test-token", null);
        assertEquals(0, BrowserBridge.authenticate(17321, HOST, AUTH, ORIGIN, unpaired, true));
        assertEquals(403, BrowserBridge.authenticate(17321, HOST, AUTH, ORIGIN, unpaired, false));
    }
}
