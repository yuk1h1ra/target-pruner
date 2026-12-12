package targetpruner.core;

import targetpruner.model.Capture;

import java.util.Map;

public record Analysis(Rules rules, Map<Rules.OverrideKey, Rules.Decision> overrides) {
    public Analysis {
        overrides = Map.copyOf(overrides);
    }

    public InitialSelector.Selection select(RequestData request, String mime) {
        return InitialSelector.select(request, mime, rules, PathSegments.normalize(request, overrides));
    }

    public String duplicateKey(RequestData request, String excludedId) {
        return new DupKeyBuilder(request, rules, overrides).key(PathSegments.normalize(request, overrides), excludedId);
    }

    public record RequestDecision(InitialSelector.Selection selection, String dupKey) {}

    public RequestDecision classify(Capture.Request request) {
        var data = RequestData.from(request);
        var path = PathSegments.normalize(data, overrides);
        return new RequestDecision(InitialSelector.select(data, null, rules, path),
                new DupKeyBuilder(data, rules, overrides).key(path, null));
    }
}
