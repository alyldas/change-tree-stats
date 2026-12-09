package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;

/** Identifies the displayed comparison; working-tree and index content can still change. */
record RevisionPair(Side before, Side after) implements TreeChange.Key {
    private record Side(Class<?> kind, String path, Object revision) {
        static Side of(ContentRevision side) {
            if (side == null) {
                return null;
            }
            VcsRevisionNumber number = side.getRevisionNumber();
            String id = number.asString();
            // An unidentified historical revision must not match another comparison of this path.
            Object key = !(side instanceof CurrentContentRevision) && (number == VcsRevisionNumber.NULL || id.isBlank())
                    ? new Object() : id;
            return new Side(side.getClass(), side.getFile().getPath(), key);
        }
    }

    static RevisionPair of(ContentRevision before, ContentRevision after) {
        return new RevisionPair(Side.of(before), Side.of(after));
    }
}
