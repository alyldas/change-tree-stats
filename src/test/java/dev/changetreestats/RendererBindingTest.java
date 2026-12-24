package dev.changetreestats;

import com.intellij.openapi.vcs.LocalFilePath;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.ui.SimpleColoredComponent;
import dev.changetreestats.TreeTestFixture.FileNode;
import java.awt.Component;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.IdentityHashMap;
import java.util.Map;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.TreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RendererBindingTest {
    private final JTree tree = new JTree();
    private final ChangesBrowserNode<?> node = ChangesBrowserNode.createRoot();
    private final SimpleColoredComponent text = new SimpleColoredComponent();
    private final TreeCellRenderer nativeRenderer =
            (t, n, s, e, l, r, f) -> {
                text.clear();
                text.append("file");
                return text;
            };
    private final StatsSettings.Options options = new StatsSettings.Options();
    private RendererBinding binding;

    private void bind() {
        options.useCustomColors = true;
        tree.setCellRenderer(nativeRenderer);
        binding = new RendererBinding(tree, renderer -> renderer == nativeRenderer, options, this::update);
    }

    private void update() {
        binding.update(Map.of(node, new LineStats(2, 1)));
    }

    private String render() {
        return render(node);
    }

    private String render(ChangesBrowserNode<?> row) {
        tree.getCellRenderer().getTreeCellRendererComponent(tree, row, false, false, row.isLeaf(), 0, false);
        return text.getCharSequence(false).toString();
    }

    @Test
    void keepsCommitCountsAndWidthsOnTheFirstPaintBeforeQueuedRefresh() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            options.useCustomColors = true;
            text.setFont(tree.getFont());
            tree.setCellRenderer(nativeRenderer);
            tree.setRootVisible(true);
            tree.setRowHeight(26);
            tree.setSize(520, 90);
            var revision = new SimpleContentRevision("one\ntwo\n", new LocalFilePath("/file", false), "rev");
            node.add(new FileNode(revision));
            tree.setModel(new DefaultTreeModel(node));
            var cached = Map.<TreeChange.Key, RevisionStats>of(RevisionPair.of(null, revision), RevisionStats.ready(new LineStats(2, 0)));
            var commit = new TreeBinding(tree, null, StatsView.COMMIT, cell -> cell == nativeRenderer,
                    options, cached, new TreeCalculationQueue.Readers(), null);
            try {
                var reopened = paintTree();
                assertEquals("file  +2 −0", render(node));
                assertEquals("file  +2 −0", render((FileNode) node.getChildAt(0)));
                int width = tree.getRowBounds(1).width;

                // Swing can measure new rows before the model property listener runs.
                var root = ChangesBrowserNode.createRoot();
                root.add(new FileNode(revision));
                var model = new DefaultTreeModel(root);
                tree.setModel(model);
                var replaced = paintTree();
                assertEquals(width, tree.getRowBounds(1).width);
                assertArrayEquals(reopened, replaced);

                // Two rebuilds with a paint in between, all within the same EDT turn.
                for (int i = 0; i < 2; i++) {
                    root.removeAllChildren();
                    root.add(new FileNode(revision));
                    model.reload();
                    var rebuilt = paintTree();
                    assertEquals(width, tree.getRowBounds(1).width);
                    assertArrayEquals(reopened, rebuilt);
                }
                root.removeAllChildren();
                var other = new SimpleContentRevision("other", new LocalFilePath("/other", false), "rev");
                root.add(new FileNode(other));
                model.reload();
                paintTree();
                assertEquals("file", render(root));
                assertEquals("file", render((FileNode) root.getChildAt(0)));
            } finally {
                commit.close();
            }
        });
    }

    private int[] paintTree() {
        tree.expandRow(0);
        return TreeTestFixture.paint(tree, tree.getWidth(), tree.getHeight());
    }

    @ParameterizedTest(name = "соседний плагин получил дерево заранее: {0}")
    @ValueSource(booleans = {true, false})
    void yieldsToDecoratorThatReinstallsItselfSynchronously(boolean alreadyInstalled) throws Exception {
        SwingUtilities.invokeAndWait(
                () -> {
                    bind();
                    var other = new OtherRenderer(tree);
                    if (alreadyInstalled) {
                        other.install();
                        assertFalse(binding.canDecorate());
                    }
                    tree.addPropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, other);

                    update();
                    update();

                    assertSame(other, tree.getCellRenderer());
                    assertFalse(binding.canDecorate());
                    assertEquals("file  other", render());
                    binding.close();
                    assertSame(other, tree.getCellRenderer());
                    assertEquals("file  other", render());
                });
    }

    @Test
    void clearsThePreviousFolderTotalEvenWhenNoFileKeyIsUnique() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            bind();
            update();
            assertEquals("file  +2 −1", render());
            binding.preview(Map.of());
            assertEquals("file", render());
            binding.close();
        });
    }

    @Test
    void resizesWhenCountsBecomeVisibleAndDisappear() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            options.showZeroCounts = false;
            bind();
            tree.setModel(new DefaultTreeModel(node));
            tree.setRootVisible(true);
            tree.setSize(600, 100);
            var zero = new LineStats(0, 0);
            var rows = new IdentityHashMap<ChangesBrowserNode<?>, LineStats>();
            rows.put(node, zero);
            binding.update(rows);
            int width = tree.getRowBounds(0).width;
            assertEquals("file", render());

            rows.put(node, new LineStats(2, 0));
            binding.rowsChanged(Map.of(node, zero));
            assertEquals("file  +2", render());
            assertTrue(tree.getRowBounds(0).width > width);

            binding.update(Map.of(node, zero));
            assertEquals("file", render());
            assertEquals(width, tree.getRowBounds(0).width);
            binding.close();
        });
    }

    @Test
    void updatesRowWidthWithoutReplacingRendererOrSelection() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            bind();
            tree.setModel(new DefaultTreeModel(node));
            tree.setRootVisible(true);
            tree.setSize(600, 100);
            update();
            tree.setSelectionRow(0);
            var renderer = tree.getCellRenderer();
            var selection = tree.getSelectionPath();
            var width = tree.getRowBounds(0).width;

            var rows = new IdentityHashMap<ChangesBrowserNode<?>, LineStats>();
            rows.put(node, new LineStats(2, 1));
            binding.update(rows);
            var previous = rows.put(node, new LineStats(123456, 765432));
            binding.rowsChanged(Map.of(node, previous));

            assertSame(renderer, tree.getCellRenderer());
            assertEquals(selection, tree.getSelectionPath());
            assertTrue(tree.getRowBounds(0).width > width);
            assertEquals("file  +123456 −765432", render());
            update();
            assertEquals(width, tree.getRowBounds(0).width);
            binding.close();
        });
    }

    @Test
    void keepsSelectionAndNativeRendererAcrossBulkWidthChanges() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            bind();
            var root = ChangesBrowserNode.createRoot();
            var rows = new IdentityHashMap<ChangesBrowserNode<?>, LineStats>();
            for (int i = 0; i < 50; i++) {
                var child = ChangesBrowserNode.createRoot();
                root.add(child);
                rows.put(child, new LineStats(1, 0));
            }
            tree.setModel(new DefaultTreeModel(root));
            tree.setRootVisible(true);
            tree.setSize(520, 200);
            tree.expandRow(0);
            binding.update(rows);
            tree.setSelectionRow(1);
            var selection = tree.getSelectionPath();
            int width = tree.getRowBounds(1).width;
            var previous = new IdentityHashMap<>(rows);
            rows.replaceAll((key, value) -> new LineStats(123456, 0));
            binding.rowsChanged(previous);
            assertEquals(selection, tree.getSelectionPath());
            assertTrue(tree.getRowBounds(1).width > width);
            assertEquals("file  +123456 −0", render((ChangesBrowserNode<?>) root.getChildAt(0)));
            binding.close();
            assertSame(nativeRenderer, tree.getCellRenderer());
        });
    }

    @Test
    void resumesAfterNativeRendererReturnsAndRestoresItOnClose() throws Exception {
        SwingUtilities.invokeAndWait(
                () -> {
                    bind();
                    update();
                    assertEquals("file  +2 −1", render());
                    var other = new OtherRenderer(tree);
                    other.install();
                    assertEquals("file  other", render());
                    tree.setCellRenderer(nativeRenderer);
                    assertEquals("file  +2 −1", render());
                });
        SwingUtilities.invokeAndWait(
                () -> {
                    assertInstanceOf(StatsRenderer.class, tree.getCellRenderer());
                    assertTrue(binding.canDecorate());
                    assertEquals("file  +2 −1", render());
                    binding.close();
                    assertSame(nativeRenderer, tree.getCellRenderer());
                });
    }

    /** Like Commit Diff Stats, retain a mutable delegate and reclaim the renderer slot. */
    private static final class OtherRenderer implements TreeCellRenderer, PropertyChangeListener {
        private final JTree tree;
        private TreeCellRenderer delegate;

        OtherRenderer(JTree tree) {
            this.tree = tree;
        }

        void install() {
            delegate = tree.getCellRenderer();
            tree.setCellRenderer(this);
        }

        @Override
        public void propertyChange(PropertyChangeEvent event) {
            if (tree.getCellRenderer() != this) {
                install();
            }
        }

        @Override
        public Component getTreeCellRendererComponent(
                JTree t,
                Object value,
                boolean selected,
                boolean expanded,
                boolean leaf,
                int row,
                boolean focus) {
            var cell =
                    (SimpleColoredComponent)
                            delegate.getTreeCellRendererComponent(
                                    t, value, selected, expanded, leaf, row, focus);
            cell.append("  other");
            return cell;
        }
    }
}
