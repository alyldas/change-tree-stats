package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultTreeModel;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeModelBenchmark extends TreeTestFixture {
    private static final int EVENTS = 1_000;
    private int visits;
    private boolean counting;
    private int[] initial;
    private int frames;

    @ParameterizedTest(name = "серия уведомлений в дереве из {0} файлов")
    @ValueSource(ints = {1_000, 5_000})
    void measuresRowNotifications(int size) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var root = ChangesBrowserNode.createRoot();
            var saved = new HashMap<TreeChange.Key, RevisionStats>();
            for (int i = 0; i < size; i++) {
                var file = new GitFile(i);
                root.add(new MeasuredNode(file));
                saved.put(RevisionPair.of(null, file), RevisionStats.ready(new LineStats(1, 0)));
            }
            var working = new WorkingFile();
            root.add(new FileNode(working));
            saved.put(RevisionPair.of(null, working), RevisionStats.ready(new LineStats(2, 0)));
            bind(root, saved);
            initial = frame();
            assertEquals("group  +" + (size + 2) + " −0", labelAt(0));
            assertEquals("file  +1 −0", labelAt(1));
        });
        awaitStableFrames();
        SwingUtilities.invokeAndWait(() -> keys = 0);

        // Warm up the same Swing notification path before measuring the first tree size.
        for (int pass = 0; pass < 10; pass++) {
            SwingUtilities.invokeAndWait(this::notifyRows);
        }
        SwingUtilities.invokeAndWait(() -> assertArrayEquals(initial, frame()));
        assertEquals(0, keys, "Warmup must not rebuild Git comparisons");

        // Count visits separately so the counter does not affect the timed batches.
        long[] times = new long[7];
        long[] throughQueue = new long[times.length];
        for (int i = 0; i < times.length; i++) {
            int sample = i;
            SwingUtilities.invokeAndWait(() -> {
                keys = 0;
                counting = sample == 0;
                long start = System.nanoTime();
                notifyRows();
                times[sample] = System.nanoTime() - start;
                counting = false;
                // Include any full snapshot queued by the notifications, before the timer fires.
                SwingUtilities.invokeLater(() -> throughQueue[sample] = System.nanoTime() - start);
            });
            SwingUtilities.invokeAndWait(() -> {
                assertArrayEquals(initial, frame());
                // Exercise the real timer after the immutable rows, outside the timed section.
                binding.filesChanged(Set.of("/edit.txt"));
            });
            awaitStableFrames();
            assertEquals(0, keys, "A label update rebuilt unrelated Git comparisons");
        }
        System.out.printf("BENCH rows=%d events=%d median_us=%d queued_us=%d child_queries=%d rebuilt_keys=%d frames=%d%n",
                size, EVENTS, medianMicros(times), medianMicros(throughQueue), visits, keys, frames);
        assertTrue(visits <= EVENTS * 4, "Unrelated rows were inspected for each notification");
    }

    private void notifyRows() {
        var model = (DefaultTreeModel) tree.getModel();
        for (int row = 0; row < EVENTS; row++) {
            model.nodesChanged((ChangesBrowserNode<?>) model.getRoot(), new int[] {row});
        }
    }

    private static long medianMicros(long[] times) {
        Arrays.sort(times, 1, times.length);
        int middle = times.length / 2;
        return (times[middle] + times[middle + 1]) / 2_000;
    }

    private void awaitStableFrames() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            boolean done = published.poll(15, TimeUnit.MILLISECONDS) != null;
            SwingUtilities.invokeAndWait(() -> assertArrayEquals(initial, frame()));
            frames++;
            if (done) {
                return;
            }
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for background publication");
    }

    private final class MeasuredNode extends FileNode {
        MeasuredNode(GitFile revision) {
            super(revision);
        }

        @Override
        public int getChildCount() {
            if (counting) {
                visits++;
            }
            return super.getChildCount();
        }
    }
}
