package dev.changetreestats;

import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.diff.Diff;
import com.intellij.util.diff.FilesTooBigForDiffException;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

record LineStats(long added, long deleted) {
    private static final Pattern LINE_END = Pattern.compile("(?<=\n)");

    static LineStats compare(String before, String after) throws FilesTooBigForDiffException {
        String left = StringUtil.convertLineSeparators(before);
        String right = StringUtil.convertLineSeparators(after);
        // Added and deleted files need only a line count, which avoids constructing a diff.
        if (left.equals(right)) {
            return new LineStats(0, 0);
        }
        if (left.isEmpty()) {
            return new LineStats(lineCount(right), 0);
        }
        if (right.isEmpty()) {
            return new LineStats(0, lineCount(left));
        }

        // Keep each terminator with its line, including a missing final newline.
        Diff.Change change = Diff.buildChanges(LINE_END.split(left), LINE_END.split(right));
        long added = 0;
        long deleted = 0;
        while (change != null) {
            added += change.inserted;
            deleted += change.deleted;
            change = change.link;
        }
        return new LineStats(added, deleted);
    }

    private static long lineCount(String text) {
        long lines = text.endsWith("\n") ? 0 : 1;
        for (int end = text.indexOf('\n'); end >= 0; end = text.indexOf('\n', end + 1)) {
            lines++;
        }
        return lines;
    }

    LineStats plus(LineStats other) {
        return new LineStats(added + other.added, deleted + other.deleted);
    }

    void appendTo(BiConsumer<String, SimpleTextAttributes> append, LineColors colors, boolean zeros) {
        boolean showAdded = zeros || added > 0;
        if (showAdded) {
            append.accept("  +" + added, colors.added());
        }
        if (zeros || deleted > 0) {
            append.accept((showAdded ? " −" : "  −") + deleted, colors.deleted());
        }
    }
}
