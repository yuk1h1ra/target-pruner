package targetpruner.capture;

import burp.api.montoya.logging.Logging;
import burp.api.montoya.proxy.http.InterceptedRequest;
import burp.api.montoya.proxy.http.InterceptedResponse;
import burp.api.montoya.proxy.http.ProxyRequestHandler;
import burp.api.montoya.proxy.http.ProxyRequestReceivedAction;
import burp.api.montoya.proxy.http.ProxyRequestToBeSentAction;
import burp.api.montoya.proxy.http.ProxyResponseHandler;
import burp.api.montoya.proxy.http.ProxyResponseReceivedAction;
import burp.api.montoya.proxy.http.ProxyResponseToBeSentAction;
import targetpruner.model.Capture;
import targetpruner.store.CaseWriter;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class ProxyCapture implements ProxyRequestHandler, ProxyResponseHandler {
    private final CaseWriter writer;
    private final Clock clock;
    private final Logging log;
    private final BridgeListener bridge;
    private final Consumer<RuntimeException> errors;
    private final AtomicBoolean warned = new AtomicBoolean();
    private final Map<Integer, String> awaiting = new HashMap<>();
    private Object awaitingSession;

    public ProxyCapture(CaseWriter writer, Clock clock, Logging log, BridgeListener bridge, Consumer<RuntimeException> errors) {
        this.writer = writer;
        this.clock = clock;
        this.log = log;
        this.bridge = bridge;
        this.errors = errors;
    }

    @Override
    public ProxyRequestReceivedAction handleRequestReceived(InterceptedRequest request) {
        try {
            Object session = writer.session();
            if (session != null) {
                long time = clock.millis();
                var service = request.httpService();
                if (bridge.isBridge(service.host(), service.port())) return ProxyRequestReceivedAction.continueWith(request);
                var capture = new Capture.Request(time, request.isInScope(), service.host(), service.port(),
                        service.secure(), request.method(), request.url(), request.toByteArray().getBytes());
                synchronized (awaiting) {
                    if (session == writer.session()) {
                        if (awaitingSession != session) {
                            awaiting.clear();
                            awaitingSession = session;
                        }
                        writer.accept(session, capture);
                        if (capture.inScope()) {
                            awaiting.put(request.messageId(), capture.id());
                        }
                    }
                }
            } else if (warned.compareAndSet(false, true)) {
                log.raiseInfoEvent("Target Pruner: 案件が開かれていません");
            }
        } catch (RuntimeException failure) {
            errors.accept(failure);
        }
        return ProxyRequestReceivedAction.continueWith(request);
    }

    @Override
    public ProxyResponseReceivedAction handleResponseReceived(InterceptedResponse response) {
        try {
            long time = clock.millis();
            Object session = writer.session();
            String id;
            synchronized (awaiting) {
                id = session == awaitingSession ? awaiting.remove(response.messageId()) : null;
            }
            if (id != null) {
                writer.accept(session, new Capture.Response(id, time, response.statusCode(),
                        response.mimeType().name(), response.toByteArray().getBytes()));
            }
        } catch (RuntimeException failure) {
            errors.accept(failure);
        }
        return ProxyResponseReceivedAction.continueWith(response);
    }

    @Override
    public ProxyRequestToBeSentAction handleRequestToBeSent(InterceptedRequest request) {
        return ProxyRequestToBeSentAction.continueWith(request);
    }

    @Override
    public ProxyResponseToBeSentAction handleResponseToBeSent(InterceptedResponse response) {
        return ProxyResponseToBeSentAction.continueWith(response);
    }
}
