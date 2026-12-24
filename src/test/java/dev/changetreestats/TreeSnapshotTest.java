package dev.changetreestats;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vcs.LocalFilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vfs.VirtualFile;
import git4idea.GitRevisionNumber;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static dev.changetreestats.TreeTestFixture.textFile;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeSnapshotTest {
    private final EmptyProgressIndicator progress = new EmptyProgressIndicator(ModalityState.nonModal());

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "символьная ревизия, false, 1",
            "повторяющийся ключ, true, 2"
    })
    void retriesUncachedPushFilesOnFirstLoad(String scenario, boolean duplicate, int added) {
        var revision = new GitText(duplicate ? "a".repeat(40) : "HEAD");
        revision.missingReads = 1;
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(null, revision)));
        if (duplicate) {
            root.add(new Node<>(new Change(null, new GitText("a".repeat(40)))));
        }
        var snapshot = new TreeSnapshot(null, root, StatsView.PUSH_FILES);
        var counts = snapshot.calculate(progress, Map.of(), new PushCache());
        assertEquals(new LineStats(added, 0), counts.rows().get(root));
        assertEquals(2, revision.reads);
    }

    @Test
    void hidesOnlyIncompletePushTotalsUntilTheRevisionRecovers() {
        var cache = new PushCache();
        var missing = new GitText("a".repeat(40));
        missing.text = null;
        var available = new SimpleContentRevision("one\ntwo", textFile("/a.txt"), new GitRevisionNumber("b".repeat(40)));
        var folder = new Node<>("folder");
        var good = new Node<>(new Change(null, available));
        folder.add(good);
        folder.add(new Node<>(new Change(null, missing)));
        var root = ChangesBrowserNode.createRoot();
        root.add(folder);
        var snapshot = new TreeSnapshot(null, root, StatsView.PUSH_FILES);
        var partial = snapshot.calculate(progress, Map.of(), cache);
        assertNull(partial.rows().get(root));
        assertNull(partial.rows().get(folder));
        assertEquals(new LineStats(2, 0), partial.rows().get(good));

        var preview = new TreePreview(null, root, StatsView.PUSH_FILES, partial.files(), cache);
        assertNull(preview.rows().get(folder));
        missing.text = "three\nfour";
        var restored = preview.snapshot().calculate(progress, partial.files(), cache);
        assertEquals(new LineStats(4, 0), restored.rows().get(folder));
        assertEquals(new LineStats(4, 0), restored.rows().get(root));
    }

    @Test
    void restoresTheSharedPushPreviewWhenADuplicateIsRemoved() {
        var cache = new PushCache();
        var revision = new GitText("a".repeat(40));
        var change = new Change(null, revision);
        cache.compare(change, progress);
        var root = ChangesBrowserNode.createRoot();
        var file = new Node<>(change);
        var duplicate = new Node<>(change);
        var third = new Node<>(change);
        root.add(file);
        root.add(duplicate);
        root.add(third);
        var preview = new TreePreview(null, root, StatsView.PUSH_FILES, Map.of(), cache);
        assertNull(preview.rows().get(file));
        assertNull(preview.rows().get(root));
        root.remove(file);
        assertTrue(preview.changeChildren(root, new Object[] {file}, false));
        assertNull(preview.rows().get(root));
        root.remove(duplicate);
        boolean updated = preview.changeChildren(root, new Object[] {duplicate}, false);
        assertTrue(updated);
        assertEquals(new LineStats(1, 0), preview.rows().get(third));
        assertEquals(new LineStats(1, 0), preview.rows().get(root));
        assertEquals(1, revision.reads);
    }

    @Test
    void keepsAMissingPushPreviewStableIfTheReadFinishesBetweenEvents() {
        var cache = new PushCache();
        var revision = new GitText("a".repeat(40));
        var change = new Change(null, revision);
        var root = ChangesBrowserNode.createRoot();
        var file = new Node<>(change);
        root.add(file);
        var preview = new TreePreview(null, root, StatsView.PUSH_FILES, Map.of(), cache);

        cache.compare(change, progress);
        var duplicate = new Node<>(change);
        root.add(duplicate);
        assertTrue(preview.changeChildren(root, new Object[] {duplicate}, true));
        assertNull(preview.rows().get(duplicate));
        root.remove(file);
        assertTrue(preview.changeChildren(root, new Object[] {file}, false));
        assertNull(preview.rows().get(root));

        var counts = preview.snapshot().calculate(progress, Map.of(), cache);
        assertEquals(new LineStats(1, 0), counts.rows().get(root));
        assertEquals(1, revision.reads);
    }

    @Test
    void indexesEachLocalRowOnceEvenWhenBothSidesUseTheSamePath() {
        var root = ChangesBrowserNode.createRoot();
        for (int i = 0; i < 3; i++) {
            root.add(new Node<>(new Change(new WorkingText("/same.txt"), new WorkingText("/same.txt"))));
        }
        var snapshot = new TreeSnapshot(null, root, StatsView.COMMIT);
        assertEquals(List.of(1, 2, 3), snapshot.rowsFor("/same.txt"));
    }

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
                .calculate(progress, Map.of());

        repo.remove(directory);
        directory = new Node<>(new Change(null, new SimpleContentRevision("", docs, "after")));
        repo.add(directory);
        var restored = new TreePreview(null, changes, StatsView.COMMIT, previous.files()).rows();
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
        var single = new TreeSnapshot(null, root, StatsView.COMMIT);
        var saved = single.calculate(progress, Map.of());

        root.add(second);
        var multiple = new TreeSnapshot(null, root, StatsView.COMMIT);
        var preview = new TreePreview(null, root, StatsView.COMMIT, saved.files()).rows();
        assertNull(preview.get(first));
        assertNull(preview.get(second));
        assertNull(preview.get(root));

        var current = multiple.calculate(progress, saved.files());
        assertEquals(new LineStats(1, 0), current.rows().get(first));
        assertEquals(new LineStats(3, 0), current.rows().get(second));
        assertEquals(new LineStats(4, 0), current.rows().get(root));
        root.remove(second);
        var restored = new TreePreview(null, root, StatsView.COMMIT, current.files()).rows();
        assertNull(restored.get(first));
    }

    @Test
    void extendsFolderTotalsUntilAnInsertionMakesAKeyAmbiguous() {
        var root = ChangesBrowserNode.createRoot();
        var left = new Node<>("left");
        var right = new Node<>("right");
        root.add(left);
        root.add(right);
        var a = new WorkingText("/a.txt");
        var b = new WorkingText("/b.txt");
        var one = new LineStats(1, 0);
        var saved = Map.<TreeChange.Key, RevisionStats>of(
                RevisionPair.of(null, a), RevisionStats.ready(one),
                RevisionPair.of(null, b), RevisionStats.ready(one));
        var preview = new TreePreview(null, root, StatsView.COMMIT, saved);
        var first = new Node<>(new Change(null, a));
        left.add(first);
        assertTrue(preview.changeChildren(left, new Object[] {first}, true));
        var second = new Node<>(new Change(null, b));
        right.add(second);
        assertTrue(preview.changeChildren(right, new Object[] {second}, true));
        assertEquals(new LineStats(2, 0), preview.rows().get(root));

        var duplicate = new Node<>(new Change(null, a));
        right.add(duplicate);
        assertTrue(preview.changeChildren(right, new Object[] {duplicate}, true));
        assertEquals(Set.of(second), preview.rows().keySet());
        assertEquals(Set.of(first, left, right, root), preview.previous().keySet());
        right.remove(duplicate);
        assertTrue(preview.changeChildren(right, new Object[] {duplicate}, false));
        assertEquals(one, preview.rows().get(first));
        assertEquals(one, preview.rows().get(left));
        assertEquals(new LineStats(2, 0), preview.rows().get(root));

        left.remove(first);
        assertTrue(preview.changeChildren(left, new Object[] {first}, false));
        assertNull(preview.rows().get(left));
        assertEquals(one, preview.rows().get(root));
        assertEquals(0, a.reads + b.reads);
    }

    @Test
    void removingAnUncachedBranchRestoresARealZeroAndExcludesTheRemovedFilesFromTheSnapshot() {
        var root = ChangesBrowserNode.createRoot();
        var kept = new WorkingText("/empty.txt");
        kept.text = "";
        var removed = new WorkingText("/new.txt");
        var folder = new Node<>("folder");
        var empty = new Node<>(new Change(null, kept));
        folder.add(new Node<>(new Change(null, removed)));
        root.add(empty);
        root.add(folder);
        var zero = new LineStats(0, 0);
        var saved = Map.<TreeChange.Key, RevisionStats>of(RevisionPair.of(null, kept), RevisionStats.ready(zero));
        var preview = new TreePreview(null, root, StatsView.COMMIT, saved);
        assertNull(preview.rows().get(root));

        root.remove(folder);
        assertTrue(preview.changeChildren(root, new Object[] {folder}, false));
        assertEquals(zero, preview.rows().get(root));
        var snapshot = preview.snapshot();
        var calculated = snapshot.calculate(progress, saved);
        assertEquals(zero, calculated.rows().get(root));
        assertEquals(0, removed.reads);
    }

    @Test
    void skipsReadingTheOtherSideOfABinaryRevision() {
        var binary = new WorkingText("/sample.txt");
        binary.text = "a\0b";
        var after = new WorkingText("/sample.txt");

        var result = RevisionStats.compare(binary, after, progress, false);
        assertEquals(RevisionStats.Status.SKIPPED, result.status());
        assertNull(result.counts());
        assertEquals(0, after.reads);
    }

    @Test
    void limitsRetriesToTheUnavailableSideOfTheComparison() {
        var before = new WorkingText("/sample.txt");
        var after = new WorkingText("/sample.txt");
        after.text = null;
        var result = RevisionStats.compare(before, after, progress, true);
        assertEquals(RevisionStats.Status.UNAVAILABLE, result.status());
        assertEquals(1, before.reads);
        assertEquals(2, after.reads);
    }

    @Test
    void distinguishesMissingContentFromAnEmptyFile() {
        var file = new WorkingText("/sample.txt");
        file.text = null;
        var unavailable = RevisionStats.compare(null, file, progress, false);
        assertEquals(RevisionStats.Status.UNAVAILABLE, unavailable.status());
        assertNull(unavailable.counts());

        file.text = "";
        var empty = RevisionStats.compare(null, file, progress, false);
        assertEquals(RevisionStats.Status.READY, empty.status());
        assertEquals(new LineStats(0, 0), empty.counts());
    }

    @Test
    void restoresMatchingRowsAndFolderTotalsBeforeReadingTheNewModel() {
        var oldFile = new WorkingText("/edited.txt");
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(null, oldFile)));
        var saved = new TreeSnapshot(null, root, StatsView.COMMIT).calculate(progress, Map.of());

        var edited = new WorkingText("/edited.txt");
        edited.text = "one\ntwo\n";
        var row = new Node<>(new Change(null, edited));
        var folder = new Node<>("folder");
        folder.add(row);
        var rebuilt = ChangesBrowserNode.createRoot();
        rebuilt.add(folder);
        var snapshot = new TreeSnapshot(null, rebuilt, StatsView.COMMIT);
        var preview = new TreePreview(null, rebuilt, StatsView.COMMIT, saved.files()).rows();

        assertEquals(new LineStats(1, 0), preview.get(row));
        assertEquals(preview.get(row), preview.get(folder));
        assertEquals(0, edited.reads);
        var current = snapshot.calculate(progress, saved.files());
        assertEquals(new LineStats(2, 0), current.rows().get(folder));
    }

    @Test
    void reusesOnlyUniqueGitObjectsAcrossModelRebuilds() {
        var revision = new GitText("a".repeat(40));
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(null, revision)));
        var saved = new TreeSnapshot(null, root, StatsView.LOG).calculate(progress, Map.of());

        var copy = new GitText("a".repeat(40));
        var rebuilt = ChangesBrowserNode.createRoot();
        rebuilt.add(new Node<>(new Change(null, copy)));
        var previous = saved.files();
        var current = new TreeSnapshot(null, rebuilt, StatsView.LOG).calculate(progress, previous);
        assertEquals(new LineStats(1, 0), current.rows().get(rebuilt));
        assertEquals(0, copy.reads);

        new TreeSnapshot(null, rebuilt, StatsView.STAGING).calculate(progress, previous);
        assertEquals(1, copy.reads);

        rebuilt.add(new Node<>(new Change(null, revision)));
        var duplicate = new TreeSnapshot(null, rebuilt, StatsView.LOG).calculate(progress, previous);
        assertEquals(2, copy.reads);
        assertEquals(2, revision.reads);
        assertEquals(new LineStats(2, 0), duplicate.rows().get(rebuilt));
    }

    @Test
    void leavesSkippedAndUnavailableSiblingsAloneUntilTheModelChanges() {
        var edited = new WorkingText("/edited.txt");
        var binary = new GitText("a".repeat(40));
        binary.text = "a\0b";
        var missing = new GitText("b".repeat(40));
        missing.text = null;
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(null, edited)));
        root.add(new Node<>(new Change(null, binary)));
        root.add(new Node<>(new Change(null, missing)));
        var snapshot = new TreeSnapshot(null, root, StatsView.COMMIT);
        var first = snapshot.calculate(progress, Map.of());

        edited.text = "one\ntwo";
        var edits = recount(snapshot, progress, Set.of("/edited.txt"));
        snapshot.apply(first, edits);
        assertEquals(1, binary.reads);
        assertEquals(1, missing.reads);
        assertEquals(new LineStats(2, 0), first.rows().get(root));

        missing.text = "available";
        var rebuilt = new TreeSnapshot(null, root, StatsView.COMMIT);
        var restored = rebuilt.calculate(progress, first.files());
        assertEquals(2, missing.reads);
        assertEquals(new LineStats(3, 0), restored.rows().get(root));
    }

    @Test
    void narrowsRowNotificationsOnlyForKnownComparisons() {
        var root = ChangesBrowserNode.createRoot();
        var working = new Node<>(new Change(null, new WorkingText("/edit.txt")));
        var git = new Node<>(new Change(null, new GitText("A1".repeat(32))));
        var symbolic = new Node<>(new Change(null, new GitText("HEAD")));
        var missing = new GitText("b".repeat(40));
        missing.text = null;
        var unavailable = new Node<>(new Change(null, missing));
        root.add(working);
        root.add(git);
        root.add(symbolic);
        root.add(unavailable);
        var snapshot = new TreeSnapshot(null, root, StatsView.COMMIT);
        var counts = snapshot.calculate(progress, Map.of());

        assertEquals(Set.of(), snapshot.checkRows(root, new Object[] {git}, counts).paths());
        assertEquals(Set.of("/edit.txt"), snapshot.checkRows(root, new Object[] {git, working}, counts).paths());
        assertEquals(TreeSnapshot.RowUpdate.RECOUNT, snapshot.checkRows(root, new Object[] {working, symbolic}, counts));
        var replaced = snapshot.checkRows(root, new Object[] {symbolic, new Node<>("replacement")}, counts);
        assertEquals(TreeSnapshot.RowUpdate.REBUILD, replaced);
        assertNull(snapshot.checkRows(root, new Object[] {unavailable}, counts).paths());
        assertNull(snapshot.checkRows(root, new Object[] {new Node<>("replacement")}, counts).paths());
        var staging = new TreeSnapshot(null, root, StatsView.STAGING);
        assertNull(staging.checkRows(root, new Object[] {working}, staging.calculate(progress, Map.of())).paths());
    }

    @Test
    void rejectsIncompleteOrInvalidGitObjectIds() {
        for (String id : Set.of("0".repeat(40), "1".repeat(39), "a".repeat(63), "b".repeat(39) + "g")) {
            assertFalse(RevisionPair.of(null, new GitText(id)).immutable());
        }
    }

    @Test
    void retriesUnavailableObjectsAndRereadsSymbolicGitRevisions() {
        var root = ChangesBrowserNode.createRoot();
        var missing = new GitText("b".repeat(40));
        missing.text = null;
        var head = new GitText("HEAD");
        root.add(new Node<>(new Change(null, missing)));
        root.add(new Node<>(new Change(null, head)));
        var saved = new TreeSnapshot(null, root, StatsView.LOG).calculate(progress, Map.of());

        missing.text = "available";
        head.text = "new\nhead";
        var rebuilt = new TreeSnapshot(null, root, StatsView.LOG);
        var current = rebuilt.calculate(progress, saved.files());
        assertEquals(new LineStats(3, 0), current.rows().get(root));
        assertEquals(2, missing.reads);
        assertEquals(2, head.reads);
    }

    @Test
    void skipsDifferentRevisionsAndIncompleteFolderTotals() {
        var path = textFile("/sample.txt");
        var old = new SimpleContentRevision("old\n", path, "before");
        var head = new SimpleContentRevision("new\nmore\n", path, "after");
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(old, head)));
        var saved = new TreeSnapshot(null, root, StatsView.LOG).calculate(progress, Map.of());

        var same = new Node<>(new Change(old, head));
        var reversed = new Node<>(new Change(head, old));
        var changedBase = new Node<>(new Change(new SimpleContentRevision("x", path, "other"), head));
        var rebuilt = ChangesBrowserNode.createRoot();
        rebuilt.add(same);
        rebuilt.add(reversed);
        rebuilt.add(changedBase);
        var restored = new TreePreview(null, rebuilt, StatsView.LOG, saved.files()).rows();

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

        var snapshot = new TreeSnapshot(null, root, StatsView.COMPARE);
        var totals = snapshot.calculate(progress, Map.of()).rows();

        assertEquals(new LineStats(2, 1), totals.get(forward));
        assertEquals(new LineStats(1, 2), totals.get(reverse));
        assertEquals(new LineStats(3, 3), totals.get(group));
        assertEquals(totals.get(group), totals.get(root));
    }

    @Test
    void checksReportedRowsButStillDetectsAReplacedNodeAndAFullReload() {
        var root = ChangesBrowserNode.createRoot();
        var first = new Node<>("first");
        var second = new Node<>("second");
        root.add(first);
        root.add(second);
        var snapshot = new TreeSnapshot(null, root, StatsView.COMMIT);
        assertFalse(snapshot.indexed());
        snapshot.calculate(progress, Map.of());
        assertTrue(snapshot.indexed());
        assertEquals(TreeSnapshot.RowUpdate.RECOUNT, snapshot.checkRows(root, new Object[] {first, second}, null));
        root.remove(second);
        var replacement = new Node<>("second");
        root.add(replacement);
        assertEquals(TreeSnapshot.RowUpdate.RECOUNT, snapshot.checkRows(root, new Object[] {first}, null));
        assertEquals(TreeSnapshot.RowUpdate.REBUILD, snapshot.checkRows(root, new Object[] {first, second}, null));
        assertEquals(TreeSnapshot.RowUpdate.REBUILD, snapshot.checkRows(root, null, null));
        assertEquals(TreeSnapshot.RowUpdate.REBUILD, snapshot.checkRows(root, new Object[] {replacement}, null));
    }

    @Test
    void waitsForAllUnknownFilesAndRestoresTotalsWhenOneIsSkipped() {
        var root = ChangesBrowserNode.createRoot();
        var group = new Node<>("folder");
        var first = new WorkingText("/first.txt");
        var second = new WorkingText("/second.txt");
        var third = new WorkingText("/third.txt");
        group.add(new Node<>(new Change(null, first)));
        group.add(new Node<>(new Change(null, second)));
        root.add(group);
        root.add(new Node<>(new Change(null, third)));
        var snapshot = new TreeSnapshot(null, root, StatsView.COMMIT);
        var counts = snapshot.calculate(progress, Map.of());
        snapshot.keepPending(counts, rowsFor(snapshot, Set.of("/first.txt", "/second.txt")), Map.of());
        assertNull(counts.rows().get(root));
        var preview = new TreePreview(null, root, StatsView.COMMIT, counts.files());
        assertNull(preview.rows().get(root));

        snapshot.apply(counts, recount(snapshot, progress, Set.of("/first.txt")));
        assertNull(counts.rows().get(group));
        assertNull(counts.rows().get(root));
        second.text = "a\0b";
        snapshot.apply(counts, recount(snapshot, progress, Set.of("/second.txt")));
        assertEquals(new LineStats(1, 0), counts.rows().get(group));
        assertEquals(new LineStats(2, 0), counts.rows().get(root));
    }

    @Test
    void refreshReadsOnlyTheEditedWorkingFile() {
        var edited = new WorkingText("/edited.txt");
        var other = new WorkingText("/other.txt");
        var root = ChangesBrowserNode.createRoot();
        root.add(new Node<>(new Change(null, edited)));
        root.add(new Node<>(new Change(null, other)));
        var tree = new TreeSnapshot(null, root, StatsView.COMMIT);
        var first = tree.calculate(progress, Map.of());

        edited.text = "original\nadditional\n";
        var edits = recount(tree, progress, Set.of("/edited.txt"));
        tree.apply(first, edits);
        var refreshed = first.rows();

        assertEquals(new LineStats(3, 0), refreshed.get(root));
        assertEquals(2, edited.reads);
        assertEquals(1, other.reads);
    }

    @Test
    void updatesSharedAncestorsAndDistinguishesZeroFromMissingCounts() {
        var first = new WorkingText("/first.txt");
        var second = new WorkingText("/second.txt");
        var root = ChangesBrowserNode.createRoot();
        var group = new Node<>("folder");
        group.add(new Node<>(new Change(null, first)));
        group.add(new Node<>(new Change(null, second)));
        root.add(group);
        var tree = new TreeSnapshot(null, root, StatsView.COMMIT);
        var counts = tree.calculate(progress, Map.of());
        first.text = null;
        second.text = "a\nb\nc";
        var changes = recount(tree, progress, Set.of("/first.txt", "/second.txt"));
        assertEquals(new LineStats(2, 0), counts.rows().get(root));
        tree.apply(counts, changes);
        assertEquals(new LineStats(3, 0), counts.rows().get(root));
        assertEquals(counts.rows().get(group), counts.rows().get(root));

        second.text = null;
        tree.apply(counts, recount(tree, progress, Set.of("/second.txt")));
        assertNull(counts.rows().get(root));
        assertNull(counts.rows().get(group));

        first.text = "";
        tree.apply(counts, recount(tree, progress, Set.of("/first.txt")));
        assertEquals(new LineStats(0, 0), counts.rows().get(group));
        var preview = new TreePreview(null, root, StatsView.COMMIT, counts.files()).rows();
        assertEquals(new LineStats(0, 0), preview.get(root));
    }

    private static Set<Integer> rowsFor(TreeSnapshot snapshot, Set<String> paths) {
        var rows = new HashSet<Integer>();
        for (String path : paths) {
            rows.addAll(snapshot.rowsFor(path));
        }
        return rows;
    }

    private static Map<Integer, RevisionStats> recount(
            TreeSnapshot snapshot, EmptyProgressIndicator progress, Set<String> paths) {
        var edits = new HashMap<Integer, RevisionStats>();
        for (int index : rowsFor(snapshot, paths)) {
            edits.put(index, snapshot.recount(progress, index));
        }
        return edits;
    }

    private static final class GitText extends SimpleContentRevision {
        String text = "original";
        int reads;
        int missingReads;

        GitText(String id) {
            super("", textFile("/sample.txt"), new GitRevisionNumber(id));
        }

        @Override
        public String getContent() {
            reads++;
            return reads <= missingReads ? null : text;
        }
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
