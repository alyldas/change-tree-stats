package dev.changetreestats;

import java.util.Map;
import java.util.Objects;

/** Sum of comparable files, including real zeroes. Unresolved files temporarily hide the sum. */
class RowTotal {
    private LineStats sum;
    private int contributors;
    private int missing;

    void adjust(LineStats delta, int known, int unknown) {
        contributors += known;
        missing += unknown;
        if (contributors == 0) {
            sum = null;
        } else if (delta != null) {
            sum = sum == null ? delta : sum.plus(delta);
        }
    }

    void addFile(LineStats counts, boolean pending) {
        adjust(counts, counts == null ? 0 : 1, pending ? 1 : 0);
    }

    void add(RowTotal child) {
        adjust(child.sum, child.contributors, child.missing);
    }

    RowTotal negated() {
        var delta = new RowTotal();
        delta.adjust(LineStats.difference(null, sum), -contributors, -missing);
        return delta;
    }

    boolean incomplete() {
        return missing != 0;
    }

    LineStats counts() {
        return incomplete() ? null : sum;
    }

    static <T> void display(T node, LineStats counts, Map<T, LineStats> rows, Map<T, LineStats> previous) {
        var before = counts == null ? rows.remove(node) : rows.put(node, counts);
        // Several edits may share an ancestor. Its original value can be absent.
        if (previous != null && !Objects.equals(before, counts) && !previous.containsKey(node)) {
            previous.put(node, before);
        }
    }
}
