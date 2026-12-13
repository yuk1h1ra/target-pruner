package targetpruner.model;

import targetpruner.core.OutputSelector;

public record ExchangeRow(String id, long captureNo, long rank, String source, boolean inScope, String host,
                          int port, boolean secure, String method, String url, long requestedAt,
                          Integer status, Long length, String mime, boolean selected, String note,
                          String dupKey, Long group, boolean excluded, String confidence, String reason,
                          String transition, boolean reviewCleared, boolean responseOmitted, boolean staticFile,
                          boolean preferred, boolean manualTransition) implements OutputSelector.Candidate {
    public boolean needsReview() {
        return !reviewCleared && !"CONFIRMED".equals(confidence);
    }

    public String target() {
        int authority = url.indexOf("://");
        if (authority < 0) return url;
        int slash = url.indexOf('/', authority + 3);
        int query = url.indexOf('?', authority + 3);
        if (query >= 0 && (slash < 0 || query < slash)) return "/" + url.substring(query);
        return slash < 0 ? "/" : url.substring(slash);
    }
}
