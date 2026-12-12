package targetpruner.model;

import java.util.UUID;

public sealed interface Capture {
    String id();

    record Request(String id, long time, boolean inScope, String host, int port, boolean secure,
                   String method, String url, byte[] bytes) implements Capture {
        public Request(long time, boolean inScope, String host, int port, boolean secure,
                       String method, String url, byte[] bytes) {
            this(UUID.randomUUID().toString(), time, inScope, host, port, secure, method, url, bytes);
        }
    }

    record Response(String id, long time, int status, String mime, byte[] bytes) implements Capture {}
}
