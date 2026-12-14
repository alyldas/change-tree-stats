package dev.changetreestats;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.sun.management.ThreadMXBean;
import java.awt.Point;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultTreeModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreePipelineBenchmark extends TreeTestFixture {
    private final JViewport viewport = new JViewport();
    private final int[] positions = {2, 64, 127};
    private final int[][] references = new int[positions.length][];
    private int[] initial;
    private boolean updated;
    private int frames;

    @ParameterizedTest(name = "память дерева из {0} файлов, рабочая копия {1}")
    @CsvSource({"1000,false", "10000,false", "50000,false", "1000,true", "10000,true", "50000,true"})
    void measuresTreeAllocations(int size, boolean local) throws Exception {
        var memory = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        var saved = new HashMap<TreeChange.Key, RevisionStats>();
        var root = ChangesBrowserNode.createRoot();
        int lines = local ? 2 : 1;
        var savedStats = RevisionStats.ready(new LineStats(lines, 0));
        for (int i = 0; i < size; i++) {
            var file = local ? new WorkingFile("/row" + i + ".txt") : new GitFile(i);
            root.add(new FileNode(file));
            saved.put(RevisionPair.of(null, file), savedStats);
        }

        // Exclude the IDE's own nodes. Measure the plugin's preview, snapshot and background pass.
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        long[] bytes = new long[3];
        long[] firstEvent = new long[bytes.length];
        long[] eventBytes = new long[bytes.length];
        for (int sample = -1; sample < bytes.length; sample++) {
            var snapshot = new AtomicReference<TreeSnapshot>();
            long[] uiBytes = new long[1];
            SwingUtilities.invokeAndWait(() -> {
                long start = memory.getCurrentThreadAllocatedBytes();
                snapshot.set(new TreePreview(project, root, StatsView.COMMIT, saved).snapshot());
                uiBytes[0] = memory.getCurrentThreadAllocatedBytes() - start;
            });
            long start = memory.getCurrentThreadAllocatedBytes();
            var counts = snapshot.get().calculate(progress, saved);
            long allocated = uiBytes[0] + memory.getCurrentThreadAllocatedBytes() - start;
            assertEquals(new LineStats(size * lines, 0), counts.rows().get(root));
            int index = sample;
            SwingUtilities.invokeAndWait(() -> {
                Object[] changed = {root.getChildAt(size - 1)};
                long before = memory.getCurrentThreadAllocatedBytes();
                long time = System.nanoTime();
                var paths = snapshot.get().checkRows(root, changed, counts).paths();
                long elapsed = System.nanoTime() - time;
                long allocatedOnEvent = memory.getCurrentThreadAllocatedBytes() - before;
                assertNotNull(paths);
                assertEquals(!local, paths.isEmpty());
                if (index >= 0) {
                    firstEvent[index] = elapsed;
                    eventBytes[index] = allocatedOnEvent;
                }
            });
            if (sample >= 0) {
                bytes[sample] = allocated;
            }
        }
        Arrays.sort(bytes);
        Arrays.sort(firstEvent);
        Arrays.sort(eventBytes);
        System.out.printf("BENCH tree_files=%d allocated_bytes=%d first_event_ns=%d event_bytes=%d local=%b%n",
                size, bytes[1], firstEvent[1], eventBytes[1], local);
    }

    @Test
    void measuresTypingUntilPaintWhileScrolling() throws Exception {
        var files = new ArrayList<WorkingFile>();
        var root = ChangesBrowserNode.createRoot();
        SwingUtilities.invokeAndWait(() -> {
            var saved = new HashMap<TreeChange.Key, RevisionStats>();
            for (int i = 0; i < 128; i++) {
                var file = new WorkingFile("/row" + i + ".txt");
                files.add(file);
                root.add(new FileNode(file));
                saved.put(RevisionPair.of(null, file), RevisionStats.ready(new LineStats(2, 0)));
            }
            bind(root, saved);
            viewport.setSize(520, 52);
            viewport.setView(tree);
            tree.setSize(520, tree.getRowCount() * tree.getRowHeight());
        });
        awaitPublication();
        SwingUtilities.invokeAndWait(() -> {
            initial = scrollTo(0);
            assertEquals("file  +2 −0", labelAt(1));
            for (int i = 0; i < positions.length; i++) {
                references[i] = scrollTo(positions[i]);
            }
        });
        int initialReads = files.stream().mapToInt(file -> file.reads).sum();
        resume.countDown();
        long first = System.nanoTime();
        long last = first;
        for (int i = 0; i < 10; i++) {
            String text = "line\n".repeat(10 + i);
            last = System.nanoTime();
            SwingUtilities.invokeAndWait(() -> {
                files.get(0).edited = true;
                files.get(0).text = text;
                ((DefaultTreeModel) tree.getModel()).nodeChanged((FileNode) root.getChildAt(0));
                checkFrame();
            });
            Thread.sleep(15);
        }
        do {
            SwingUtilities.invokeAndWait(this::checkFrame);
            if (!updated) {
                Thread.sleep(15);
            }
        } while (!updated && System.nanoTime() - last < TimeUnit.SECONDS.toNanos(8));
        long end = System.nanoTime();
        assertTrue(updated);
        int reads = files.stream().mapToInt(file -> file.reads).sum() - initialReads;
        System.out.printf("BENCH typing_ms=%d last_edit_to_paint_ms=%d reads=%d frames=%d%n",
                (end - first) / 1_000_000, (end - last) / 1_000_000, reads, frames);
        assertEquals(1, reads, "The edit caused unrelated files to be read again");
    }

    private void checkFrame() {
        int position = frames++ % positions.length;
        assertArrayEquals(references[position], scrollTo(positions[position]));
        int[] visible = scrollTo(0);
        updated = labelAt(1).equals("file  +19 −0");
        if (!updated) {
            assertArrayEquals(initial, visible);
            assertEquals("file  +2 −0", labelAt(1));
        }
        assertEquals(updated ? "group  +273 −0" : "group  +256 −0", labelAt(0));
    }

    private int[] scrollTo(int row) {
        viewport.setViewPosition(new Point(0, row * tree.getRowHeight()));
        var pixels = paint(viewport, 520, 52);
        assertEquals(row * tree.getRowHeight(), viewport.getViewPosition().y);
        return pixels;
    }
}
