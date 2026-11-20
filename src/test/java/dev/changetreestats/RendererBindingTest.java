package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.ui.SimpleColoredComponent;
import java.awt.Component;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.Map;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.TreeCellRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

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
        binding = new RendererBinding(tree, renderer -> renderer == nativeRenderer);
    }

    private void update() {
        binding.update(Map.of(node, new LineStats(2, 1)), options);
    }

    private String render() {
        tree.getCellRenderer().getTreeCellRendererComponent(tree, node, false, false, true, 0, false);
        return text.getCharSequence(false).toString();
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
                    }
                    tree.addPropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, other);

                    update();
                    update();

                    assertSame(other, tree.getCellRenderer());
                    assertEquals("file  other", render());
                    binding.close();
                    assertSame(other, tree.getCellRenderer());
                    assertEquals("file  other", render());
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
                    assertSame(nativeRenderer, tree.getCellRenderer());
                });
        SwingUtilities.invokeAndWait(
                () -> {
                    assertInstanceOf(StatsRenderer.class, tree.getCellRenderer());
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
