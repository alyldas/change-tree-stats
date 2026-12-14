package dev.changetreestats;

import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.util.ui.tree.TreeModelAdapter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import javax.swing.event.TreeModelEvent;
import javax.swing.tree.DefaultTreeModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeBindingTest extends TreeTestFixture {
    private int width;
    private int[] initial;
    private boolean recovered;

    private void showFiles(WorkingFile... files) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var root = ChangesBrowserNode.createRoot();
            for (var file : files) {
                root.add(new FileNode(file));
            }
            bind(root, Map.of());
        });
        awaitPublication();
    }

    private void showCachedFile(WorkingFile file) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var root = ChangesBrowserNode.createRoot();
            root.add(new FileNode(file));
            bind(root, Map.of(RevisionPair.of(null, file), RevisionStats.ready(new LineStats(2, 0))));
            initial = frame();
        });
    }

    @Test
    void keepsCountsUntilTheTimerPublishesAndResizesOnlyTheEditedBranch() throws Exception {
        var file = new WorkingFile();
        SwingUtilities.invokeAndWait(() -> {
            var root = ChangesBrowserNode.createRoot();
            var saved = new HashMap<TreeChange.Key, RevisionStats>();
            var nodes = new ArrayList<FileNode>();
            nodes.add(new FileNode(file));
            saved.put(RevisionPair.of(null, file), RevisionStats.ready(new LineStats(2, 0)));
            for (int i = 0; i < 100; i++) {
                var revision = new GitFile(i);
                nodes.add(new FileNode(revision));
                saved.put(RevisionPair.of(null, revision), RevisionStats.ready(new LineStats(1, 0)));
            }
            bind(root, saved);
            var model = (DefaultTreeModel) tree.getModel();
            keys = 0;
            for (var node : nodes) {
                model.insertNodeInto(node, root, root.getChildCount());
            }
            assertEquals(100, keys);
            tree.expandRow(0);
            tree.getCellRenderer().getTreeCellRendererComponent(tree, root, false, true, false, 0, false);
            assertEquals("group  +102 −0", cell.getCharSequence(false).toString());
            assertEquals(cell.getPreferredSize().width, tree.getRowBounds(0).width);
            initial = frame();
            width = tree.getRowBounds(1).width;
            assertEquals("file  +2 −0", cell.getCharSequence(false).toString());
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(100, keys);
            tree.setCellRenderer(renderer());
            assertArrayEquals(initial, frame());
            assertEquals(width, tree.getRowBounds(1).width);
            tree.getPreferredSize();
            rendered.clear();
            file.edited = true;
            binding.filesChanged(Set.of("/edit.txt"));
        });

        // Hold the real worker across a paint after the debounce timer fires.
        assertTrue(reading.await(10, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> assertArrayEquals(initial, frame()));
        resume.countDown();
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            tree.getPreferredSize();
            assertEquals(Set.of(tree.getModel().getRoot(), tree.getPathForRow(1).getLastPathComponent()), rendered);
            assertTrue(tree.getRowBounds(1).width > width);
            frame();
            assertEquals("file  +101 −0", cell.getCharSequence(false).toString());

            var model = (DefaultTreeModel) tree.getModel();
            var root = (ChangesBrowserNode<?>) model.getRoot();
            keys = 0;
            while (root.getChildCount() > 1) {
                model.removeNodeFromParent((FileNode) root.getChildAt(root.getChildCount() - 1));
            }
            assertEquals(99, keys);
            frame();
            assertEquals("file  +101 −0", cell.getCharSequence(false).toString());
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> assertEquals(99, keys));
    }

    @Test
    void stopsBeforeReadingTheSecondRevisionWhenTheFirstReadIsCancelled() {
        var progress = new EmptyProgressIndicator();
        var after = new WorkingFile();
        var before = new SimpleContentRevision("old", after.getFile(), "rev") {
            @Override
            public String getContent() {
                progress.cancel();
                return "old";
            }
        };
        var root = ChangesBrowserNode.createRoot();
        root.add(new ChangesBrowserNode<Change>(new Change(before, after)) {});
        var snapshot = new TreeSnapshot(project, root, StatsView.COMMIT);
        assertThrows(ProcessCanceledException.class, () -> snapshot.calculate(progress, Map.of()));
        assertEquals(0, after.reads);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "отмена первого чтения с новой правкой, 1, true, 101",
        "отмена первого чтения без новой правки, 1, false, 3",
        "отмена чтения после правки, 2, false, 3"
    })
    void recoversFromPlatformCancellation(String scenario, int cancelAt, boolean editAgain, int lines) throws Exception {
        var file = new WorkingFile() {
            @Override
            public String getContent() {
                if (++reads == cancelAt) {
                    throw new ProcessCanceledException();
                }
                return reads == 1 ? "one\ntwo" : "line\n".repeat(lines);
            }
        };
        showCachedFile(file);
        if (cancelAt == 2) {
            awaitPublication();
            SwingUtilities.invokeAndWait(() -> binding.filesChanged(Set.of("/edit.txt")));
        }
        assertTrue(cancelled.await(10, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> {
            assertArrayEquals(initial, frame());
            if (editAgain) {
                binding.filesChanged(Set.of("/edit.txt"));
            }
        });
        awaitFileLabel("file  +" + lines + " −0");
        assertEquals(cancelAt + 1, file.reads);
        SwingUtilities.invokeAndWait(() -> assertEquals("group  +" + lines + " −0", labelAt(0)));
    }

    @Test
    void stopsAfterOneAutomaticRetryAndKeepsThePreview() throws Exception {
        var file = new WorkingFile() {
            @Override
            public String getContent() {
                reads++;
                if (reads > 1) {
                    throw new ProcessCanceledException();
                }
                return "one\ntwo";
            }
        };
        showFiles(file);
        SwingUtilities.invokeAndWait(() -> {
            initial = frame();
            binding.filesChanged(Set.of("/edit.txt"));
        });
        awaitPublication();
        awaitPublication();
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(550);
        do {
            Thread.sleep(16);
            SwingUtilities.invokeAndWait(() -> assertArrayEquals(initial, frame()));
        } while (System.nanoTime() < until);
        assertEquals(3, file.reads);
    }

    @ParameterizedTest(name = "изменённый файл уже был в кеше: {0}")
    @ValueSource(booleans = {false, true})
    void publishesUnrelatedRowsWhileTheEditedFileWaitsForItsOwnRefresh(boolean cached) throws Exception {
        var file = new WorkingFile();
        file.edited = true;
        var sibling = new WorkingFile("/other.txt");
        var root = ChangesBrowserNode.createRoot();
        SwingUtilities.invokeAndWait(() -> {
            var saved = new HashMap<TreeChange.Key, RevisionStats>();
            var one = RevisionStats.ready(new LineStats(1, 0));
            if (cached) {
                saved.put(RevisionPair.of(null, file), one);
            }
            saved.put(RevisionPair.of(null, sibling), one);
            root.add(new FileNode(file));
            root.add(new FileNode(sibling));
            for (int i = 0; i < 50; i++) {
                var unchanged = new GitFile(i);
                saved.put(RevisionPair.of(null, unchanged), one);
                root.add(new FileNode(unchanged));
            }
            bind(root, saved);
            tree.getPreferredSize();
            rendered.clear();
        });

        assertTrue(reading.await(10, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> {
            file.text = "new\n".repeat(55);
            binding.filesChanged(Set.of("/edit.txt"));
        });
        resume.countDown();
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            tree.getPreferredSize();
            if (cached) {
                // Both totals changed, but neither label got wider.
                assertTrue(rendered.isEmpty());
            }
            initial = frame();
            assertEquals(cached ? "file  +1 −0" : "file", labelAt(1));
            assertEquals(cached ? "group  +53 −0" : "group", labelAt(0));
        });

        awaitFileLabel("file  +55 −0");
        SwingUtilities.invokeAndWait(() -> assertEquals("group  +107 −0", labelAt(0)));
        assertEquals(1, sibling.reads);
    }

    @ParameterizedTest(name = "замена строки до первого тика таймера: {0}")
    @ValueSource(booleans = {false, true})
    void validatesEarlyNotificationsBeforePublishing(boolean replace) throws Exception {
        var original = new WorkingFile();
        var replacement = new WorkingFile("/replacement.txt");
        replacement.edited = true;
        replacement.text = "line\n".repeat(6);
        var root = ChangesBrowserNode.createRoot();
        resume.countDown();
        SwingUtilities.invokeAndWait(() -> {
            root.add(new FileNode(original));
            bind(root, Map.of());
            initial = frame();
            // The snapshot callback is already queued. It will start the timer after this event is queued.
            SwingUtilities.invokeLater(() -> {
                if (replace) {
                    root.remove(0);
                    root.add(new FileNode(replacement));
                }
                var model = (DefaultTreeModel) tree.getModel();
                for (int i = 0; i < 100; i++) {
                    model.nodesChanged(root, new int[] {0});
                }
            });
        });
        awaitFileLabel(replace ? "file  +6 −0" : "file  +2 −0");
        assertEquals(1, original.reads);
        assertEquals(replace ? 1 : 0, replacement.reads);
    }

    @Test
    void keepsTheFirstReadDuringRowNotifications() throws Exception {
        var file = new WorkingFile();
        file.edited = true;
        var sibling = new WorkingFile("/other.txt");
        var node = new FileNode(file);
        var git = new GitFile(1);
        var committed = new FileNode(git);
        SwingUtilities.invokeAndWait(() -> {
            var root = ChangesBrowserNode.createRoot();
            root.add(node);
            root.add(new FileNode(sibling));
            root.add(committed);
            var two = RevisionStats.ready(new LineStats(2, 0));
            bind(root, Map.of(
                    RevisionPair.of(null, file), two,
                    RevisionPair.of(null, sibling), two,
                    RevisionPair.of(null, git), RevisionStats.ready(new LineStats(1, 0))));
            initial = frame();
        });
        assertTrue(reading.await(10, TimeUnit.SECONDS));
        for (int i = 0; i < 10; i++) {
            SwingUtilities.invokeAndWait(() -> {
                file.text = "line\n".repeat(12);
                var model = (DefaultTreeModel) tree.getModel();
                model.nodeChanged(node);
                model.nodeChanged(committed);
                assertArrayEquals(initial, frame());
            });
            Thread.sleep(15);
        }
        resume.countDown();
        awaitFileLabel("file  +12 −0");
        SwingUtilities.invokeAndWait(() -> assertEquals("group  +15 −0", labelAt(0)));
        assertEquals(1, sibling.reads);
    }

    @Test
    void repaintsEqualWidthCountsWithoutNotifyingTheModel() throws Exception {
        var file = new WorkingFile();
        int[] events = new int[1];
        showFiles(file);
        resume.countDown();
        SwingUtilities.invokeAndWait(() -> {
            initial = frame();
            width = tree.getRowBounds(1).width;
            tree.getModel().addTreeModelListener(new TreeModelAdapter() {
                @Override
                protected void process(TreeModelEvent event, EventType type) {
                    if (type == EventType.NodesChanged) {
                        events[0]++;
                    }
                }
            });
            file.edited = true;
            file.text = "line\n".repeat(3);
            binding.filesChanged(Set.of("/edit.txt"));
        });
        awaitFileLabel("file  +3 −0");
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("group  +3 −0", labelAt(0));
            assertEquals(width, tree.getRowBounds(1).width);
        });
        assertEquals(0, events[0]);
    }

    @Test
    void keepsThePreviewWhenOneReadTemporarilyFails() throws Exception {
        var file = new WorkingFile() {
            @Override
            public String getContent() {
                if (reads == 1) {
                    reads++;
                    return null;
                }
                return super.getContent();
            }
        };
        showFiles(file);
        SwingUtilities.invokeAndWait(() -> {
            initial = frame();
            file.edited = true;
            binding.filesChanged(Set.of("/edit.txt"));
        });
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> assertArrayEquals(initial, frame()));
        resume.countDown();
        awaitFileLabel("file  +101 −0");
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("file  +101 −0", labelAt(1));
            assertEquals("group  +101 −0", labelAt(0));
        });
        assertEquals(3, file.reads);
    }

    @Test
    void publishesTheFirstFileWhileTypingInAnother() throws Exception {
        var first = new WorkingFile();
        var second = new WorkingFile("/other.txt");
        showFiles(first, second);
        SwingUtilities.invokeAndWait(() -> {
            initial = frame();
            first.edited = true;
            binding.filesChanged(Set.of("/edit.txt"));
        });
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        long start = System.nanoTime();
        do {
            SwingUtilities.invokeAndWait(() -> {
                second.edited = true;
                binding.filesChanged(Set.of("/other.txt"));
                resume.countDown();
                var pixels = frame();
                recovered = "file  +101 −0".equals(labelAt(1));
                if (!recovered) {
                    assertArrayEquals(initial, pixels);
                }
            });
            Thread.sleep(15);
        } while (!recovered && System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(700));
        assertTrue(recovered);
        assertEquals(2, first.reads);
        assertEquals(1, second.reads);
        SwingUtilities.invokeAndWait(() -> assertEquals("group  +103 −0", labelAt(0)));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            published.poll(15, TimeUnit.MILLISECONDS);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("file  +101 −0", labelAt(1));
                recovered = "group  +202 −0".equals(labelAt(0));
            });
        } while (!recovered && System.nanoTime() < deadline);
        assertTrue(recovered);
        assertEquals(2, second.reads);
    }

    @Test
    void publishesReadyRowsAndDiscardsAnOvertakenReadInTheSameBatch() throws Exception {
        var slow = new WorkingFile();
        var fast = new WorkingFile("/fast.txt") {
            @Override
            public String getContent() {
                reads++;
                return edited ? "line\n".repeat(4) : "one\ntwo";
            }
        };
        showFiles(slow, fast);
        SwingUtilities.invokeAndWait(() -> {
            slow.edited = true;
            fast.edited = true;
            binding.filesChanged(Set.of("/edit.txt", "/fast.txt"));
        });
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("file  +2 −0", labelAt(1));
            assertEquals("file  +4 −0", labelAt(2));
            assertEquals("group  +6 −0", labelAt(0));
            initial = frame();
            slow.text = "line\n".repeat(7);
            binding.filesChanged(Set.of("/edit.txt"));
        });
        resume.countDown();
        awaitFileLabel("file  +7 −0");
        SwingUtilities.invokeAndWait(() -> assertEquals("group  +11 −0", labelAt(0)));
        assertEquals(2, fast.reads);
    }

    @Test
    void skipsSupersededReadsBeforeTheyLeaveTheQueue() throws Exception {
        var blocked = new CountDownLatch(2);
        var root = ChangesBrowserNode.createRoot();
        var queued = new WorkingFile("/queued");
        root.add(new FileNode(queued));
        for (String path : List.of("/a", "/b")) {
            root.add(new FileNode(new WorkingFile(path) {
                @Override
                public String getContent() {
                    if (reads > 0) {
                        edited = true;
                        text = "one\ntwo";
                        blocked.countDown();
                    }
                    return super.getContent();
                }
            }));
        }
        SwingUtilities.invokeAndWait(() -> bind(root, Map.of()));
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            initial = frame();
            binding.filesChanged(new LinkedHashSet<>(List.of("/a", "/b", "/queued")));
        });
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> {
            queued.edited = true;
            binding.filesChanged(Set.of("/queued"));
        });
        resume.countDown();
        awaitFileLabel("file  +101 −0");
        assertEquals(2, queued.reads);
        SwingUtilities.invokeAndWait(() -> assertEquals("group  +105 −0", labelAt(0)));
    }

    @ParameterizedTest(name = "повторное открытие дерева: {0}")
    @ValueSource(booleans = {false, true})
    void keepsReaderLimitAcrossModelReplacements(boolean reopen) throws Exception {
        var blocked = new CountDownLatch(2);
        var replacement = new CountDownLatch(1);
        var root = ChangesBrowserNode.createRoot();
        class Revision extends WorkingFile {
            private final boolean replaced;

            Revision(String path, boolean replaced) {
                super(path);
                this.replaced = replaced;
            }

            @Override
            public String getContent() {
                if (replaced) {
                    replacement.countDown();
                    return "one\ntwo\nthree";
                }
                if (reads > 0) {
                    edited = true;
                    blocked.countDown();
                }
                return super.getContent();
            }
        }
        root.add(new FileNode(new Revision("/a", false)));
        root.add(new FileNode(new Revision("/b", false)));
        SwingUtilities.invokeAndWait(() -> bind(root, Map.of()));
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> binding.filesChanged(Set.of("/a", "/b")));
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> {
            var next = ChangesBrowserNode.createRoot();
            next.add(new FileNode(new Revision("/a", true)));
            var cached = reopen ? binding.close() : Map.<TreeChange.Key, RevisionStats>of();
            tree.setModel(new DefaultTreeModel(next));
            if (reopen) {
                attach(cached);
            }
            tree.expandRow(0);
            initial = frame();
            assertEquals("file  +2 −0", labelAt(1));
        });
        try {
            for (int i = 0; i < 30; i++) {
                Thread.sleep(16);
                assertEquals(1, replacement.getCount(), "A third read started while both readers were busy");
                SwingUtilities.invokeAndWait(() -> assertArrayEquals(initial, frame()));
            }
        } finally {
            resume.countDown();
        }
        assertTrue(replacement.await(5, TimeUnit.SECONDS));
        awaitFileLabel("file  +3 −0");
        SwingUtilities.invokeAndWait(() -> assertEquals("group  +3 −0", labelAt(0)));
    }

    private void awaitFileLabel(String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            published.poll(15, TimeUnit.MILLISECONDS);
            SwingUtilities.invokeAndWait(() -> {
                var pixels = frame();
                recovered = expected.equals(labelAt(1));
                if (!recovered) {
                    assertArrayEquals(initial, pixels);
                }
            });
        } while (!recovered && System.nanoTime() < deadline);
        assertTrue(recovered, "The updated file was never published");
    }
}
