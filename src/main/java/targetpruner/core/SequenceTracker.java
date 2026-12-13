package targetpruner.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class SequenceTracker {
    public record Range(long first, long last) {}
    public record Gap(long first, long last, long timeFrom, long timeTo) {
        public boolean contains(long time) {
            return time >= Math.min(timeFrom, timeTo) && time <= Math.max(timeFrom, timeTo);
        }
    }
    public record Receipt(long ackSeq, List<Range> missing, List<Gap> gaps) {}
    public record Received(BrowserRoutes.Event event, long receivedAt) {}

    private SequenceTracker() {}

    public static Receipt receipt(List<Received> received, long now) {
        var coverage = new ArrayList<Range>();
        var gaps = new ArrayList<Gap>();
        for (var row : received) {
            var event = row.event();
            coverage.add(new Range(event.seq(), event.seq()));
            if ("gap".equals(event.type()) && event.fromSeq() > 0 && event.toSeq() >= event.fromSeq()
                    && event.toSeq() <= event.seq()) {
                coverage.add(new Range(event.fromSeq(), event.toSeq()));
                gaps.add(new Gap(event.fromSeq(), event.toSeq(), event.timeFrom(), event.timeTo()));
            }
        }
        coverage.sort(Comparator.comparingLong(Range::first));
        var missing = new ArrayList<Range>();
        var events = received.stream().sorted(Comparator.comparingLong(r -> r.event().seq())).toList();
        long end = 0;
        long ack = 0;
        int index = 0;
        for (var range : coverage) {
            if (range.first > end + 1) {
                while (index < events.size() && events.get(index).event().seq() < range.first) index++;
                Range hole = new Range(end + 1, range.first - 1);
                if (index < events.size() && now - events.get(index).receivedAt() >= 300_000) {
                    long to = events.get(index).event().time();
                    long from = index == 0 ? to : events.get(index - 1).event().time();
                    gaps.add(new Gap(hole.first, hole.last, from, to));
                } else {
                    missing.add(hole);
                }
            }
            end = Math.max(end, range.last);
            if (missing.isEmpty()) ack = end;
        }
        return new Receipt(ack, List.copyOf(missing), List.copyOf(gaps));
    }
}
