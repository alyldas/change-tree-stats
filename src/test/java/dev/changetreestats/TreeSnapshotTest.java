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
import static org.junit.jupiter.api.Assertions.assertNull;

class TreeSnapshotTest {
    @Test
    void preservesCommitTotalsWhileRefreshingASkippedDirectoryBesideATextFile() {
        var docs = new LocalFilePath("/docs", true);
        var yaml = new WorkingText("/back/common/tests/acceptance.suite.yml");
        yaml.text = "one\ntwo\n";
        var file = new Node<>(new Change(null, yaml));
        var tests = new Node<>("back/common/tests");
        tests.add(file);
        var repo = new Node<>("market-backend");
        repo.add(tests);
        var directory = new Node<>(new Change(null, new SimpleContentRevision("", docs, "before")));
        repo.add(directory);
        var changes = ChangesBrowserNode.createRoot();
        changes.add(repo);
        var previous = new TreeSnapshot(null, changes, StatsView.COMMIT)
                .calculate(new EmptyProgressIndicator(ModalityState.nonModal()), null, Set.of());

        repo.remove(directory);
        directory = new Node<>(new Change(null, new SimpleContentRevision("", docs, "after")));
        repo.add(directory);
        var restored = new TreeSnapshot(null, changes, StatsView.COMMIT).restore(previous.files());
        var expected = new LineStats(2, 0);
        assertEquals(expected, restored.get(file));
        assertEquals(expected, restored.get(tests));
        assertEquals(expected, restored.get(repo));
        assertEquals(expected, restored.get(changes));
        assertNull(restored.get(directory));
        assertEquals(1, yaml.reads);
    }

    @Test
    void keepsDistinctRowsWithTheSameKeyAndWaitsForTheirOwnCountsAfterRebuild() {
        var file = new WorkingText("/same.txt");
        var other = new WorkingText("/same.txt");
        other.text = "one\ntwo\nthree\n";
        var first = new Node<>(new Change(null, file));
        var second = new Node<>(new Change(null, other));
        var root = ChangesBrowserNode.createRoot();
        root.add(first);
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        var single = new TreeSnapshot(null, root, StatsView.COMMIT);
        var saved = single.calculate(progress, null, Set.of());

        root.add(second);
        var multiple = new TreeSnapshot(null, root, StatsView.COMMIT);
        var preview = multiple.restore(saved.files());
        assertNull(preview.get(first));
        assertNull(preview.get(second));
        assertNull(preview.get(root));

        var current = multiple.calculate(progress, null, Set.of());
        assertEquals(new LineStats(1, 0), current.rows().get(first));
        assertEquals(new LineStats(3, 0), current.rows().get(second));
        assertEquals(new LineStats(4, 0), current.rows().get(root));
        assertNull(single.restore(current.files()).get(first));
    }

    @Test
    void skipsReadingTheOtherSideOfABinaryRevision() {
        var binary = new WorkingText("/sample.txt");
        binary.text = "a\0b";
        var after = new WorkingText("/sample.txt");

        assertNull(RevisionStats.compare(binary, after));
        assertEquals(0, after.reads);
    }

    @Test
    void restoresMatchingRowsAndFolderTotalsBeforeReadingTheNewModel() {
        var oldFile = new WorkingText("/edited.txt");
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(null, oldFile)));
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        var saved = new TreeSnapshot(null, root, StatsView.COMMIT).calculate(progress, null, Set.of());

        var edited = new WorkingText("/edited.txt");
        edited.text = "one\ntwo\n";
        var row = new Node<>(new Change(null, edited));
        var folder = new Node<>("folder");
        folder.add(row);
        var rebuilt = ChangesBrowserNode.createRoot();
        rebuilt.add(folder);
        var snapshot = new TreeSnapshot(null, rebuilt, StatsView.COMMIT);
        var preview = snapshot.restore(saved.files());

        assertEquals(new LineStats(1, 0), preview.get(row));
        assertEquals(preview.get(row), preview.get(folder));
        assertEquals(0, edited.reads);
        var current = snapshot.calculate(progress, null, Set.of());
        assertEquals(new LineStats(2, 0), current.rows().get(folder));
    }

    @Test
    void skipsDifferentRevisionsAndIncompleteFolderTotals() {
        var path = textFile("/sample.txt");
        var old = new SimpleContentRevision("old\n", path, "before");
        var head = new SimpleContentRevision("new\nmore\n", path, "after");
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(old, head)));
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        var saved = new TreeSnapshot(null, root, StatsView.LOG).calculate(progress, null, Set.of());

        var same = new Node<>(new Change(old, head));
        var reversed = new Node<>(new Change(head, old));
        var changedBase = new Node<>(new Change(new SimpleContentRevision("x", path, "other"), head));
        var rebuilt = ChangesBrowserNode.createRoot();
        rebuilt.add(same);
        rebuilt.add(reversed);
        rebuilt.add(changedBase);
        var restored = new TreeSnapshot(null, rebuilt, StatsView.LOG).restore(saved.files());

        assertEquals(new LineStats(2, 1), restored.get(same));
        assertNull(restored.get(reversed));
        assertNull(restored.get(changedBase));
        assertNull(restored.get(rebuilt));
    }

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
        var totals = snapshot.calculate(progress, null, Set.of()).rows();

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
        var first = tree.calculate(progress, null, Set.of()).rows();

        edited.text = "original\nadditional\n";
        var refreshed = tree.calculate(progress, first, Set.of("/edited.txt")).rows();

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
