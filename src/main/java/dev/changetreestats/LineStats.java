package dev.changetreestats;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.diff.Diff;
import com.intellij.util.diff.FilesTooBigForDiffException;

record LineStats(long added, long deleted) {
    private static final int BLOCK = 4096;

    static LineStats compare(String before, String after, ProgressIndicator progress) throws FilesTooBigForDiffException {
        progress.checkCanceled();
        String left = StringUtil.convertLineSeparators(before);
        progress.checkCanceled();
        String right = StringUtil.convertLineSeparators(after);
        progress.checkCanceled();
        int length = Math.min(left.length(), right.length());
        // Below two blocks a direct diff is cheaper than scanning both boundaries.
        if (length >= 2 * BLOCK) {
            int prefix = commonPrefix(left, right, length, progress);
            int suffix = commonSuffix(left, right, length - prefix, progress);
            if (prefix + suffix > Math.max(left.length(), right.length()) / 2) {
                left = left.substring(prefix, left.length() - suffix);
                right = right.substring(prefix, right.length() - suffix);
            }
        }
        // Added and deleted files need only a line count.
        if (left.equals(right)) {
            return new LineStats(0, 0);
        }
        if (left.isEmpty()) {
            return new LineStats(lineCount(right, progress), 0);
        }
        if (right.isEmpty()) {
            return new LineStats(0, lineCount(left, progress));
        }

        String[] oldLines = splitLines(left, progress);
        String[] newLines = splitLines(right, progress);
        progress.checkCanceled();
        Diff.Change change = Diff.buildChanges(oldLines, newLines);
        progress.checkCanceled();
        long added = 0;
        long deleted = 0;
        while (change != null) {
            progress.checkCanceled();
            added += change.inserted;
            deleted += change.deleted;
            change = change.link;
        }
        return new LineStats(added, deleted);
    }

    // Exclude only complete lines. A matching fragment at an edit boundary still belongs to the diff.
    private static int commonPrefix(String left, String right, int limit, ProgressIndicator progress) {
        int end = 0;
        while (limit - end >= BLOCK && left.regionMatches(end, right, end, BLOCK)) {
            progress.checkCanceled();
            end += BLOCK;
        }
        while (end < limit && left.charAt(end) == right.charAt(end)) {
            end++;
        }
        return left.lastIndexOf('\n', end - 1) + 1;
    }

    private static int commonSuffix(String left, String right, int limit, ProgressIndicator progress) {
        int size = 0;
        while (limit - size >= BLOCK
                && left.regionMatches(left.length() - size - BLOCK, right, right.length() - size - BLOCK, BLOCK)) {
            progress.checkCanceled();
            size += BLOCK;
        }
        while (size < limit && left.charAt(left.length() - size - 1) == right.charAt(right.length() - size - 1)) {
            size++;
        }
        int start = left.length() - size;
        int other = right.length() - size;
        if ((start == 0 || left.charAt(start - 1) == '\n') && (other == 0 || right.charAt(other - 1) == '\n')) {
            return size;
        }
        int newline = left.indexOf('\n', start);
        return newline < 0 ? 0 : left.length() - newline - 1;
    }

    // Keep the terminator so the diff detects a missing final newline.
    private static String[] splitLines(String text, ProgressIndicator progress) {
        String[] lines = new String[lineCount(text, progress)];
        int start = 0;
        for (int i = 0; i < lines.length; i++) {
            if (i % BLOCK == 0) {
                progress.checkCanceled();
            }
            int end = text.indexOf('\n', start);
            int next = end < 0 ? text.length() : end + 1;
            lines[i] = text.substring(start, next);
            start = next;
        }
        return lines;
    }

    private static int lineCount(String text, ProgressIndicator progress) {
        int lines = text.endsWith("\n") ? 0 : 1;
        for (int end = text.indexOf('\n'); end >= 0; end = text.indexOf('\n', end + 1)) {
            if (lines % BLOCK == 0) {
                progress.checkCanceled();
            }
            lines++;
        }
        return lines;
    }

    static LineStats difference(LineStats after, LineStats before) {
        long added = (after == null ? 0 : after.added) - (before == null ? 0 : before.added);
        long deleted = (after == null ? 0 : after.deleted) - (before == null ? 0 : before.deleted);
        return new LineStats(added, deleted);
    }

    LineStats plus(LineStats other) {
        return new LineStats(added + other.added, deleted + other.deleted);
    }
}
