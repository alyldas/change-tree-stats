package dev.changetreestats;

import com.intellij.dvcs.push.ui.CommitNode;
import com.intellij.dvcs.push.ui.PushLogTreeModel;
import com.intellij.mock.MockApplication;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.AsyncExecutionService;
import com.intellij.openapi.application.impl.AsyncExecutionServiceImpl;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.vcs.LocalFilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangesTreeCompatibilityProvider;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.changes.ui.BackendChangesTreeCompatibilityProvider;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vcs.changes.ui.DefaultChangesGroupingPolicy;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.ui.CheckboxTree;
import com.intellij.ui.CheckedTreeNode;
import com.intellij.util.ui.tree.TreeModelAdapter;
import com.intellij.vcs.log.VcsFullCommitDetails;
import com.intellij.vcs.log.VcsUser;
import com.intellij.vcs.log.impl.HashImpl;
import com.intellij.vcs.log.impl.VcsCommitMetadataImpl;
import git4idea.GitRevisionNumber;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.event.TreeModelEvent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PushBindingTest extends TreeTestFixture {
    private final CheckedTreeNode root = new CheckedTreeNode();
    private final CheckedTreeNode repo = new CheckedTreeNode("repo");
    private final StatsSettings.Options options = new StatsSettings.Options();
    private final PushCache cache = new PushCache();
    private PushBinding push;
    private CheckboxTree.CheckboxTreeCellRenderer renderer;

    private void setCommits(Commit... commits) {
        repo.removeAllChildren();
        for (var commit : commits) {
            repo.add(new CommitNode(project, commit));
        }
        if (push == null) {
            open();
        } else {
            ((DefaultTreeModel) tree.getModel()).nodeStructureChanged(repo);
        }
    }

    private void open() {
        root.add(repo);
        renderer = new CheckboxTree.CheckboxTreeCellRenderer() {
            @Override
            public void validate() {
                super.validate();
                // Without a window the text component otherwise stays at 0 × 0 during painting.
                doLayout();
            }

            @Override
            public void customizeRenderer(JTree tree, Object value, boolean selected, boolean expanded,
                    boolean leaf, int row, boolean focus) {
                getTextRenderer().append(value instanceof CommitNode ? "commit" : "repo");
            }
        };
        tree = new JTree(root);
        tree.setCellRenderer(renderer);
        tree.setRootVisible(false);
        tree.setSize(520, 104);
        tree.setRowHeight(26);
        tree.expandRow(0);
        options.useCustomColors = true;
        push = new PushBinding(project, tree, options, new TreeCalculationQueue.Readers(), cache);
    }

    private String label(DefaultMutableTreeNode node) {
        tree.getCellRenderer().getTreeCellRendererComponent(tree, node, false, true, node.isLeaf(), 0, false);
        return renderer.getTextRenderer().getCharSequence(false).toString();
    }

    private int[] pushFrame(int width) {
        tree.setSize(width, 104);
        return paint(tree, width, 104);
    }

    @AfterEach
    void closePush() throws Exception {
        if (push != null) {
            SwingUtilities.invokeAndWait(push::close);
            push = null;
        }
    }

    @Test
    void combinesRevisionsAndPreservesLabelsOnReplacement() throws Exception {
        var first = new Revision("/a.txt", "a", "one\ntwo\n");
        var last = new Revision("/a.txt", "b", "one\n");
        var older = new Commit("a", new Change(null, first));
        var newer = new Commit("b", new Change(first, last));
        SwingUtilities.invokeAndWait(() -> setCommits(newer, older));
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo  +1 −0", label(repo));
            assertEquals("commit  +0 −1", label((CommitNode) repo.getChildAt(0)));
            assertEquals("commit  +2 −0", label((CommitNode) repo.getChildAt(1)));
            int[] before = pushFrame(520);
            int[] narrow = pushFrame(240);
            var installed = tree.getCellRenderer();
            setCommits(newer, older);
            tree.expandRow(0);
            assertArrayEquals(before, pushFrame(520));
            assertArrayEquals(narrow, pushFrame(240));
            assertSame(installed, tree.getCellRenderer());
            assertEquals(1, jobs.get());
            assertEquals(1, modalPublications.get());
            options.showFolderTotals = false;
            push.updatePresentation();
            assertFalse(Arrays.equals(before, pushFrame(520)));
            assertFalse(Arrays.equals(narrow, pushFrame(240)));
            options.showZeroCounts = false;
            push.updatePresentation();
            assertEquals("repo", label(repo));
            assertEquals("commit  −1", label((CommitNode) repo.getChildAt(0)));
            options.showFolderTotals = true;
            push.updatePresentation();
            assertEquals("repo  +1", label(repo));
            assertEquals(1, jobs.get());
            push.close();
            push = null;
            assertSame(renderer, tree.getCellRenderer());
        });
    }

    @Test
    void keepsTheNetTotalWhileRetryingAnUnavailableIntermediateRevision() throws Exception {
        var missing = new Revision("/a.txt", "a", "old");
        missing.missingReads = Integer.MAX_VALUE;
        var last = new Revision("/a.txt", "b", "one");
        var good = new Commit("c", new Change(null, new Revision("/c.txt", "c", "one\ntwo")));
        var newer = new Commit("b", new Change(missing, last));
        var older = new Commit("a", new Change(null, missing));
        SwingUtilities.invokeAndWait(() -> setCommits(good, newer, older));
        awaitPublication();
        var reference = new AtomicReference<int[]>();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo  +3 −0", label(repo));
            reference.set(pushFrame(520));
            setCommits(good, newer, older);
            tree.expandRow(0);
            assertArrayEquals(reference.get(), pushFrame(520));
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo  +3 −0", label(repo));
            options.showFolderTotals = false;
            push.updatePresentation();
            setCommits(good, newer, older);
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            tree.expandRow(0);
            assertEquals("repo", label(repo));
            int before = jobs.get();
            options.showFolderTotals = true;
            push.updatePresentation();
            assertArrayEquals(reference.get(), pushFrame(520));
            assertEquals(before, jobs.get());
            missing.interruptions = 2;
            setCommits(good, newer, older);
        });
        awaitPublication();
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            tree.expandRow(0);
            assertEquals("commit  +2 −0", label((CommitNode) repo.getChildAt(0)));
            assertArrayEquals(reference.get(), pushFrame(520));
            setCommits(older);
            assertEquals("repo", label(repo));
        });
        awaitPublication();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "один коммит, false, 1, 2",
            "два коммита, true, 2, 4"
    })
    void calculatesOnlyMissingTotalsWhenEnabled(String scenario, boolean multiple, int expectedJobs, int added)
            throws Exception {
        options.showFolderTotals = false;
        var first = new Commit("a", new Change(null, new WorkingFile()));
        var second = new Commit("b", new Change(null, new WorkingFile("/b.txt")));
        var commits = multiple ? new Commit[] {second, first} : new Commit[] {first};
        SwingUtilities.invokeAndWait(() -> setCommits(commits));
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo", label(repo));
            options.showFolderTotals = true;
            push.updatePresentation();
            assertEquals(expectedJobs, jobs.get());
        });
        if (multiple) {
            awaitPublication();
        }
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo  +" + added + " −0", label(repo));
            options.showFolderTotals = false;
            push.updatePresentation();
            options.showFolderTotals = true;
            push.updatePresentation();
            assertEquals("repo  +" + added + " −0", label(repo));
            assertEquals(expectedJobs, jobs.get());
        });
    }

    @Test
    void waitsForAllCommitsAndKeepsExistingRowsDuringLoadMore() throws Exception {
        var current = new Revision("/a.txt", "b", "one\ntwo");
        var older = new WorkingFile("/older.txt");
        older.edited = true;
        var newest = new Commit("b", new Change(null, current));
        SwingUtilities.invokeAndWait(() -> {
            repo.add(new CommitNode(project, newest));
            repo.add(new DefaultMutableTreeNode("..."));
            open();
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo", label(repo));
            setCommits(newest, new Commit("a", new Change(null, older)));
            assertEquals("commit  +2 −0", label((CommitNode) repo.getChildAt(0)));
            assertEquals("repo", label(repo));
        });
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        resume.countDown();
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> assertEquals("repo  +103 −0", label(repo)));
        assertEquals(1, current.reads);
    }

    @Test
    void retriesOnlyUnavailableFilesOnReloadAndNeverShowsAPartialTotal() throws Exception {
        var good = new Revision("/a.txt", "a", "one\ntwo");
        var missing = new Revision("/b.txt", "a", "one\ntwo");
        missing.missingReads = 2;
        var commit = new Commit("a", new Change(null, good), new Change(null, missing));
        SwingUtilities.invokeAndWait(() -> setCommits(commit));
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo", label(repo));
            assertEquals("commit", label((CommitNode) repo.getChildAt(0)));
            assertEquals(2, missing.reads);
            setCommits(commit);
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo  +4 −0", label(repo));
            assertEquals("commit  +4 −0", label((CommitNode) repo.getChildAt(0)));
        });
        assertEquals(3, missing.reads);
        assertEquals(1, good.reads);
    }

    @Test
    void keepsUnchangedRowsAndDropsDetachedRepositoriesOnRootRefresh() throws Exception {
        SwingUtilities.invokeAndWait(() -> setCommits(new Commit("a", new Change(null, new WorkingFile()))));
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            var model = (DefaultTreeModel) tree.getModel();
            var updates = new AtomicInteger();
            model.addTreeModelListener(new TreeModelAdapter() {
                @Override
                protected void process(TreeModelEvent event, EventType type) {
                    if (type == EventType.NodesChanged) {
                        updates.incrementAndGet();
                    }
                }
            });
            var before = pushFrame(520);
            model.nodeStructureChanged(root);
            tree.expandRow(0);
            assertArrayEquals(before, pushFrame(520));
            assertEquals(0, updates.get());
            model.removeNodeFromParent(repo);
            assertTrue(((StatsRenderer) tree.getCellRenderer()).rows().isEmpty());
        });
    }

    @Test
    void updatesOnlyTheAffectedRepositoryAndReusesRowsForStyleChanges() throws Exception {
        var visits = new AtomicInteger();
        var other = new CheckedTreeNode("other");
        SwingUtilities.invokeAndWait(() -> {
            // Swing may inspect sibling checkboxes when a row grows. Count only commit lookups.
            other.add(new CommitNode(project, new Commit("a", new Change(null, new WorkingFile()))) {
                @Override
                public VcsFullCommitDetails getUserObject() {
                    visits.incrementAndGet();
                    return super.getUserObject();
                }
            });
            root.add(other);
            open();
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            visits.set(0);
            setCommits(new Commit("b", new Change(null, new WorkingFile("/b.txt"))));
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(0, visits.get());
            options.addedRgb = 0x112233;
            push.updatePresentation();
            assertEquals(0, visits.get());
            assertEquals("repo  +2 −0", label(other));
            assertEquals("repo  +2 −0", label(repo));
        });
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "обе панели дождались одной ревизии, false, 1",
            "левая панель отключена во время чтения, true, 2"
    })
    void sharesAnInFlightGitRevisionWithTheFilesPane(String scenario, boolean disable, int expectedReads)
            throws Exception {
        var reads = new AtomicInteger();
        var revision = new SimpleContentRevision("one\ntwo", textFile("/a.txt"), new GitRevisionNumber("a".repeat(40))) {
            @Override
            public String getContent() {
                if (reads.incrementAndGet() > 1) {
                    return super.getContent();
                }
                reading.countDown();
                try {
                    assertTrue(resume.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
                return super.getContent();
            }
        };
        SwingUtilities.invokeAndWait(() -> setCommits(new Commit("a", new Change(null, revision))));
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        var files = ChangesBrowserNode.createRoot();
        files.add(new FileNode(revision));
        var input = new TreeSnapshot(project, files, StatsView.PUSH_FILES);
        var started = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> {
                started.countDown();
                return input.calculate(new EmptyProgressIndicator(), Map.of(), cache);
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            try {
                assertThrows(TimeoutException.class, () -> result.get(100, TimeUnit.MILLISECONDS));
                if (disable) {
                    closePush();
                    // The new owner must finish before the cancelled provider returns.
                    var replacement = result.get(2, TimeUnit.SECONDS);
                    assertEquals(new LineStats(2, 0), replacement.rows().get(files));
                }
            } finally {
                resume.countDown();
            }
            var rows = result.get(5, TimeUnit.SECONDS).rows();
            assertEquals(new LineStats(2, 0), rows.get(files));
        }
        awaitPublication();
        // A late completion of the old read must not evict the replacement.
        var cached = input.calculate(new EmptyProgressIndicator(), Map.of(), cache);
        assertEquals(new LineStats(2, 0), cached.rows().get(files));
        assertEquals(expectedReads, reads.get());
    }

    @Test
    void retriesAnInterruptedCommitOnce() throws Exception {
        var revision = new Revision("/a.txt", "a", "one\ntwo");
        revision.interruptions = 1;
        SwingUtilities.invokeAndWait(() -> setCommits(new Commit("a", new Change(null, revision))));
        awaitPublication();
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> assertEquals("repo  +2 −0", label(repo)));
        assertEquals(2, revision.reads);
    }

    @Test
    void ignoresLateCountsFromThePreviousTarget() throws Exception {
        var old = new WorkingFile();
        old.edited = true;
        SwingUtilities.invokeAndWait(() -> setCommits(new Commit("a", new Change(null, old))));
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> setCommits(new Commit("b", new Change(null, new WorkingFile()))));
        awaitPublication();
        resume.countDown();
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("repo  +2 −0", label(repo));
            assertEquals("commit  +2 −0", label((CommitNode) repo.getChildAt(0)));
        });
    }

    @Test
    void restoresCachedCountsOnTheFirstFrameWhenReturningToACommit() throws Exception {
        var a = new Revision("/a.txt", "a", "one\ntwo");
        var b = new Revision("/b.txt", "b", "one");
        SwingUtilities.invokeAndWait(() -> openFiles(files(a)));
        awaitPublication();
        var reference = new AtomicReference<int[]>();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("file  +2 −0", labelAt(1));
            reference.set(frame());
            tree.setModel(files(b));
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("file  +1 −0", labelAt(1));
            tree.setModel(files(a));
            var firstFrame = frame();
            assertArrayEquals(reference.get(), firstFrame);
            assertEquals("group  +2 −0", labelAt(0));
        });
    }

    private void openFiles(TreeModel model) {
        tree = new JTree(model);
        tree.setSize(520, 52);
        tree.setRowHeight(26);
        cell.setFont(tree.getFont());
        tree.setCellRenderer(renderer());
        options.useCustomColors = true;
        binding = new TreeBinding(tree, project, StatsView.PUSH_FILES, unused -> true,
                options, Map.of(), new TreeCalculationQueue.Readers(), cache);
    }

    private DefaultTreeModel files(SimpleContentRevision revision) {
        var root = ChangesBrowserNode.createRoot();
        root.add(new FileNode(revision));
        return new DefaultTreeModel(root);
    }

    @Test
    void publishesPushFilesInTheDialogAndKeepsSelection() throws Exception {
        var app = (MockApplication) ApplicationManager.getApplication();
        app.registerService(AsyncExecutionService.class, new AsyncExecutionServiceImpl());
        app.registerService(ChangesTreeCompatibilityProvider.class, new BackendChangesTreeCompatibilityProvider());
        var path = new LocalFilePath("/file.txt", false) {
            @Override
            public boolean isNonLocal() {
                return true;
            }

            @Override
            public FileType getFileType() {
                return PlainTextFileType.INSTANCE;
            }
        };
        var revision = new SimpleContentRevision("one\ntwo", path, new GitRevisionNumber("a".repeat(40)));
        var model = new PushLogTreeModel(project);
        model.setCommitNodes(List.of(new CommitNode(project, new Commit("a", new Change(null, revision)))));
        var files = model.buildTreeModelSync(new DefaultChangesGroupingPolicy.Factory());
        SwingUtilities.invokeAndWait(() -> {
            openFiles(files);
            tree.setSelectionRow(1);
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(1, modalPublications.get());
            assertEquals("file  +2 −0", labelAt(1));
            assertEquals(1, tree.getSelectionRows()[0]);
        });
    }

    private static final class Revision extends SimpleContentRevision {
        int reads;
        int missingReads;
        int interruptions;

        Revision(String path, String id, String text) {
            super(text, textFile(path), new GitRevisionNumber(id.repeat(40)));
        }

        @Override
        public String getContent() {
            reads++;
            if (interruptions > 0) {
                interruptions--;
                throw new ProcessCanceledException();
            }
            return reads <= missingReads ? null : super.getContent();
        }
    }

    private record User(String getName, String getEmail) implements VcsUser {}

    private static final class Commit extends VcsCommitMetadataImpl implements VcsFullCommitDetails {
        private static final User USER = new User("User", "user@example.com");
        private final List<Change> changes;

        Commit(String id, Change... changes) {
            super(HashImpl.build(id.repeat(40)), List.of(), 0, new LightVirtualFile("root"), id, USER, id, USER, 0);
            this.changes = List.of(changes);
        }

        @Override
        public Collection<Change> getChanges() {
            assertFalse(SwingUtilities.isEventDispatchThread());
            return changes;
        }

        @Override
        public Collection<Change> getChanges(int parentIndex) {
            return getChanges();
        }
    }
}
