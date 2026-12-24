package dev.changetreestats;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.BinaryContentRevision;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.limits.FileSizeLimit;
import com.intellij.util.diff.FilesTooBigForDiffException;
import git4idea.diff.GitSubmoduleContentRevision;
import java.io.IOException;

/** Reads the two sides of an IDE comparison on a worker thread. */
record RevisionStats(LineStats counts, Status status) {
    enum Status { PENDING, READY, SKIPPED, UNAVAILABLE }

    private static final RevisionStats PENDING = new RevisionStats(null, Status.PENDING);
    private static final RevisionStats SKIPPED = new RevisionStats(null, Status.SKIPPED);
    private static final RevisionStats UNAVAILABLE = new RevisionStats(null, Status.UNAVAILABLE);

    boolean awaitingCounts(StatsView view) {
        return (status == Status.PENDING && counts == null)
                || (status == Status.UNAVAILABLE && (view == StatsView.PUSH_FILES || view == StatsView.PUSH_COMMITS));
    }

    static RevisionStats pending(LineStats preview) {
        return preview == null ? PENDING : new RevisionStats(preview, Status.PENDING);
    }

    static RevisionStats ready(LineStats counts) {
        return new RevisionStats(counts, Status.READY);
    }

    static RevisionStats shelf(LineStats counts) {
        return counts == null ? UNAVAILABLE : ready(counts);
    }

    static RevisionStats compare(
            ContentRevision before, ContentRevision after, ProgressIndicator progress, boolean refresh) {
        progress.checkCanceled();
        if ((before == null && after == null) || shouldSkip(before) || shouldSkip(after)) {
            return SKIPPED;
        }

        try {
            String left = content(before, progress, refresh);
            progress.checkCanceled();
            if (left == null) {
                return UNAVAILABLE;
            }
            if (left.indexOf('\0') >= 0) {
                return SKIPPED;
            }
            progress.checkCanceled();
            String right = content(after, progress, refresh);
            progress.checkCanceled();
            if (right == null) {
                return UNAVAILABLE;
            }
            return right.indexOf('\0') >= 0
                    ? SKIPPED : ready(LineStats.compare(left, right, progress));
        } catch (FilesTooBigForDiffException tooLarge) {
            return SKIPPED;
        }
    }

    private static String content(ContentRevision revision, ProgressIndicator progress, boolean refresh) {
        if (revision == null) {
            return "";
        }
        String text = read(revision);
        if (text == null && refresh) {
            // Keep the preview while retrying just the unavailable side, once.
            progress.checkCanceled();
            return read(revision);
        }
        return text;
    }

    private static String read(ContentRevision revision) {
        try {
            return loadContent(revision);
        } catch (VcsException | IOException unavailable) {
            return null;
        }
    }

    // Kotlin revision providers can propagate I/O errors outside the Java interface's throws clause.
    private static String loadContent(ContentRevision revision) throws VcsException, IOException {
        return revision.getContent();
    }

    private static boolean shouldSkip(ContentRevision revision) {
        if (revision == null) {
            return false;
        }
        if (hasNoText(revision)) {
            return true;
        }
        if (revision instanceof CurrentContentRevision current) {
            VirtualFile file = current.getVirtualFile();
            if (file != null
                    && FileSizeLimit.isTooLargeForContentLoading(file.getLength(), file.getExtension())) {
                return true;
            }
        }
        return revision.getFile().getFileType().isBinary();
    }

    // These can be identified on the EDT without opening a file or resolving a revision.
    static boolean hasNoText(ContentRevision revision) {
        return revision instanceof BinaryContentRevision
                || revision instanceof GitSubmoduleContentRevision
                || revision != null && revision.getFile().isDirectory();
    }
}
