package dev.changetreestats;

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
final class RevisionStats {
    private RevisionStats() {}

    static LineStats compare(ContentRevision before, ContentRevision after) {
        if ((before == null && after == null) || shouldSkip(before) || shouldSkip(after)) {
            return null;
        }

        try {
            String left = content(before);
            if (isUnavailableOrBinary(left)) {
                return null;
            }
            String right = content(after);
            return isUnavailableOrBinary(right) ? null : LineStats.compare(left, right);
        } catch (VcsException | IOException | FilesTooBigForDiffException unavailable) {
            // The IDE can show a file whose historical or staged content is unavailable.
            return null;
        }
    }

    private static boolean isUnavailableOrBinary(String text) {
        return text == null || text.indexOf('\0') >= 0;
    }

    private static String content(ContentRevision revision) throws VcsException, IOException {
        // An absent side represents an addition or deletion. A failed read returns null.
        return revision == null ? "" : revision.getContent();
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
