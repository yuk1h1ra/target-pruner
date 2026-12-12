package targetpruner.core;

import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

final class PathSegments {
    private static final Gson JSON = new Gson();
    private static final Pattern ID = Pattern.compile("[0-9]+|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"
            + "|(?=[0-9a-fA-F]*[0-9])[0-9a-fA-F]{16,}|(?=[A-Za-z0-9_-]*[A-Za-z])(?=[A-Za-z0-9_-]*[0-9])[A-Za-z0-9_-]{20,}");

    private PathSegments() {}

    // The tagged representation distinguishes a literal "{id}" from an ID.
    static List<List<String>> normalize(RequestData request, Map<Rules.OverrideKey, Rules.Decision> overrides) {
        List<List<String>> segments = new ArrayList<>();
        for (String segment : request.path()) {
            var decision = overrides.isEmpty() ? null
                    : overrides.get(new Rules.OverrideKey(Rules.Kind.SEGMENT, request.host(), JSON.toJson(segments)));
            boolean id = !segment.isEmpty() && (decision == Rules.Decision.ID
                    || decision == null && ID.matcher(segment).matches());
            segments.add(id ? List.of() : List.of(segment));
        }
        return segments;
    }
}
