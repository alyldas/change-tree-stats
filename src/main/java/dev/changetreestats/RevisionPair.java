package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import git4idea.GitRevisionNumber;
import java.util.HexFormat;

/** Identifies the displayed comparison; working-tree and index content can still change. */
record RevisionPair(Side before, Side after) implements TreeChange.Key {
    private record Side(Class<?> kind, String path, Object revision, boolean git) {
        static Side of(ContentRevision side) {
            if (side == null) {
                return null;
            }
            VcsRevisionNumber number = side.getRevisionNumber();
            String id = number.asString();
            // An unidentified historical revision must not match another comparison of this path.
            Object key = !(side instanceof CurrentContentRevision) && (number == VcsRevisionNumber.NULL || id.isBlank())
                    ? new Object() : id;
            boolean git = number instanceof GitRevisionNumber && !(side instanceof CurrentContentRevision);
            return new Side(side.getClass(), side.getFile().getPath(), key, git);
        }

        // Only full SHA-1 or SHA-256 names. Git uses all zeros for a missing object.
        boolean immutable() {
            if (!git || !(revision instanceof String id) || (id.length() != 40 && id.length() != 64)) {
                return false;
            }
            boolean nonzero = false;
            for (int i = 0; i < id.length(); i++) {
                char digit = id.charAt(i);
                if (!HexFormat.isHexDigit(digit)) {
                    return false;
                }
                nonzero |= digit != '0';
            }
            return nonzero;
        }
    }

    static RevisionPair of(ContentRevision before, ContentRevision after) {
        return new RevisionPair(Side.of(before), Side.of(after));
    }

    boolean immutable() {
        return (before == null || before.immutable()) && (after == null || after.immutable());
    }
}
