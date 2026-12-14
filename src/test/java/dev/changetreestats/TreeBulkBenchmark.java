package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultTreeModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeBulkBenchmark extends TreeTestFixture {
    private final LinkedHashSet<String> paths = new LinkedHashSet<>();
    private final ArrayList<WorkingFile> files = new ArrayList<>();
    private JTree reference;

    private void prepareFiles(int size) throws Exception {
        var root = ChangesBrowserNode.createRoot();
        for (int i = 0; i < size; i++) {
            var path = "/queued" + i + ".txt";
            paths.add(path);
            var file = new WorkingFile(path);
            files.add(file);
            root.add(new FileNode(file));
        }
        SwingUtilities.invokeAndWait(() -> bind(root, Map.of()));
        awaitPublication();
    }

    @Test
    void measuresQueueAllocationsWhileReadersAreBlocked() throws Exception {
        var memory = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        prepareFiles(5_000);
        files.forEach(file -> file.edited = true);
        long[] bytes = new long[1];
        SwingUtilities.invokeAndWait(() -> {
            binding.filesChanged(paths);
            bytes[0] = memory.getCurrentThreadAllocatedBytes();
        });
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> {
            bytes[0] = memory.getCurrentThreadAllocatedBytes() - bytes[0];
            binding.close();
            binding = null;
        });
        resume.countDown();
        awaitPublication();
        System.out.printf("BENCH queued=5000 edt_bytes=%d%n", bytes[0]);
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 1_000, 5_000})
    void measuresBulkEdits(int size) throws Exception {
        prepareFiles(size);
        var groupNode = ChangesBrowserNode.createRoot();
        var fileNode = new FileNode(files.getFirst());
        groupNode.add(fileNode);
        groupNode.add(new FileNode(files.get(1)));
        SwingUtilities.invokeAndWait(() -> {
            reference = new JTree(new DefaultTreeModel(groupNode));
            reference.setRowHeight(tree.getRowHeight());
            reference.setSize(tree.getSize());
            reference.expandRow(0);
        });
        var options = new StatsSettings.Options();
        options.useCustomColors = true;
        var style = LineStyle.from(options, null);
        int before = jobs.get();
        resume.countDown();
        for (var file : files) {
            file.text = "a\nb\nc";
            file.edited = true;
        }
        long start = System.nanoTime();
        SwingUtilities.invokeAndWait(() -> binding.filesChanged(paths));
        int frames = 0;
        var total = new AtomicInteger(2 * size);
        do {
            SwingUtilities.invokeAndWait(() -> {
                var pixels = frame();
                String group = labelAt(0);
                assertTrue(group.startsWith("group  +") && group.endsWith(" −0"), group);
                int lines = Integer.parseInt(group.substring(8, group.length() - 3));
                assertTrue(lines >= total.get() && lines <= 3 * size, group);
                total.set(lines);
                String file = labelAt(1);
                assertTrue(file.equals("file  +2 −0") || file.equals("file  +3 −0"), file);
                int fileLines = file.equals("file  +3 −0") ? 3 : 2;
                // Render a fresh reference with the current totals and no cached row widths.
                reference.setCellRenderer(new StatsRenderer(renderer(), Map.of(
                        groupNode, new LineStats(lines, 0), fileNode, new LineStats(fileLines, 0)), style));
                assertArrayEquals(frame(reference), pixels, group + " / " + file);
            });
            frames++;
            if (total.get() == 3 * size) {
                break;
            }
            Thread.sleep(15);
        } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30));
        assertEquals(3 * size, total.get());
        assertTrue(jobs.get() - before <= 2);
        assertEquals(2 * size, files.stream().mapToInt(file -> file.reads).sum());
        System.out.printf("BENCH bulk=%d jobs=%d publications=%d ms=%d frames=%d%n",
                size, jobs.get() - before, published.size(), (System.nanoTime() - start) / 1_000_000, frames);
    }
}
