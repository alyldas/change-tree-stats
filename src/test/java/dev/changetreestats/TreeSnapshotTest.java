package dev.changetreestats;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vcs.LocalFilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vfs.VirtualFile;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TreeSnapshotTest {
    @Test
    void sumsNestedChangesUsingEachNodesRevisionOrder() {
        var path = textFile("/sample.txt");
        var oldText = new SimpleContentRevision("old\n", path, "branch");
        var newText = new SimpleContentRevision("new\nextra\n", path, "worktree");
        var forward = new Node<>(new Change(oldText, newText));
        var reverse = new Node<>(new Change(newText, oldText));
        var group = new Node<>("folder");
        var root = ChangesBrowserNode.createRoot();
        root.add(group);
        group.add(forward);
        group.add(reverse);

        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        var snapshot = new TreeSnapshot(null, root, StatsView.COMPARE);
        var totals = snapshot.calculate(progress, null, Set.of());

        assertEquals(new LineStats(2, 1), totals.get(forward));
        assertEquals(new LineStats(1, 2), totals.get(reverse));
        assertEquals(new LineStats(3, 3), totals.get(group));
        assertEquals(totals.get(group), totals.get(root));
    }

    @Test
    void refreshReadsOnlyTheEditedWorkingFile() {
        var edited = new WorkingText("/edited.txt");
        var other = new WorkingText("/other.txt");
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(null, edited)));
        root.add(new Node<>(new Change(null, other)));
        var tree = new TreeSnapshot(null, root, StatsView.COMMIT);
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        var first = tree.calculate(progress, null, Set.of());

        edited.text = "original\nadditional\n";
        var refreshed = tree.calculate(progress, first, Set.of("/edited.txt"));

        assertEquals(new LineStats(3, 0), refreshed.get(root));
        assertEquals(2, edited.reads);
        assertEquals(1, other.reads);
    }

    private static LocalFilePath textFile(String path) {
        return new LocalFilePath(path, false) {
            @Override
            public FileType getFileType() {
                return PlainTextFileType.INSTANCE;
            }
        };
    }

    private static final class WorkingText extends CurrentContentRevision {
        String text = "original\n";
        int reads;

        WorkingText(String path) {
            super(textFile(path));
        }

        @Override
        public VirtualFile getVirtualFile() {
            return null;
        }

        @Override
        public String getContent() {
            reads++;
            return text;
        }
    }

    private static final class Node<T> extends ChangesBrowserNode<T> {
        Node(T value) {
            super(value);
        }
    }
}
