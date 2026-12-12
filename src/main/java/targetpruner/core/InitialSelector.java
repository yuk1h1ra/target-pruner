package targetpruner.core;

import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class InitialSelector {
    private static final Set<String> OMIT = Set.of("OPTIONS", "HEAD", "TRACE", "CONNECT");
    private static final Set<String> INCLUDE = Set.of("POST", "PUT", "PATCH", "DELETE");

    private InitialSelector() {}

    public record Selection(boolean selected, String note, boolean selectedByPath) {}

    static Selection select(RequestData request, String mime, Rules rules, List<List<String>> path) {
        if (!request.inScope() || OMIT.contains(request.method())) return new Selection(false, "", false);
        if (INCLUDE.contains(request.method()) || request.query().stream().anyMatch(p -> !rules.ignored(p.name()))) {
            return new Selection(true, "", false);
        }
        String segment = request.lastSegment();
        int dot = segment.lastIndexOf('.');
        if (rules.staticMime(mime) || dot >= 0 && rules.staticExtensions().contains(segment.substring(dot + 1).toLowerCase(Locale.ROOT))) {
            return new Selection(false, "", false);
        }
        return path.stream().anyMatch(List::isEmpty) ? new Selection(true, rules.pathIdNote(), true)
                : new Selection(false, "", false);
    }
}
