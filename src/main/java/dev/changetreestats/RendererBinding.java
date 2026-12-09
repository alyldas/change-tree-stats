package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.Map;
import java.util.function.Predicate;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicTreeUI;
import javax.swing.tree.TreeCellRenderer;

/** Share the Swing renderer slot with the IDE and other plugins. All calls run on the EDT. */
final class RendererBinding implements PropertyChangeListener {
    private final JTree tree;
    private final Predicate<TreeCellRenderer> isNative;
    private final Runnable rendererChanged;
    private StatsRenderer installed;
    private boolean closed;

    RendererBinding(JTree tree, Predicate<TreeCellRenderer> isNative, Runnable rendererChanged) {
        this.tree = tree;
        this.isNative = isNative;
        this.rendererChanged = rendererChanged;
        tree.addPropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, this);
    }

    boolean canDecorate() {
        var current = tree.getCellRenderer();
        return (installed != null && current == installed) || isNative.test(current);
    }

    void refreshSettings(StatsSettings.Options options) {
        if (installed != null) {
            update(installed.rows(), options);
        }
    }

    void update(Map<ChangesBrowserNode<?>, LineStats> totals, StatsSettings.Options options) {
        if (closed || !canDecorate()) {
            return;
        }
        TreeCellRenderer current = tree.getCellRenderer();
        var colors = LineColors.from(options);
        if (installed != null && current == installed) {
            boolean layoutChanged = installed.update(totals, options, colors);
            if (!layoutChanged) {
                tree.repaint();
                return;
            }
            if (tree.getUI() instanceof BasicTreeUI ui) {
                // Refresh Swing's cached row widths while retaining the renderer and active selection.
                ui.setLeftChildIndent(ui.getLeftChildIndent());
                tree.repaint();
                return;
            }
        }
        // Always unwrap our own renderer before installing its replacement.
        TreeCellRenderer base = current instanceof StatsRenderer previous ? previous.delegate : current;
        // A new renderer invalidates Swing's cached row widths.
        installed = new StatsRenderer(base, totals, options.showFolderTotals, options.showZeroCounts, colors);
        tree.setCellRenderer(installed);
    }

    @Override
    public void propertyChange(PropertyChangeEvent event) {
        TreeCellRenderer current = tree.getCellRenderer();
        if (installed != null && current == installed) {
            return;
        }
        if (installed != null) {
            // Another plugin may keep delegating to this object after taking over.
            installed.release();
            installed = null;
        }
        if (isNative.test(current)) {
            // Let every listener finish handling the replacement before touching the slot.
            SwingUtilities.invokeLater(
                    () -> {
                        if (!closed && tree.getCellRenderer() == current) {
                            rendererChanged.run();
                        }
                    });
        } else {
            rendererChanged.run();
        }
    }

    void close() {
        closed = true;
        tree.removePropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, this);
        if (installed != null) {
            installed.release();
            if (tree.getCellRenderer() == installed) {
                tree.setCellRenderer(installed.delegate);
            }
            installed = null;
        }
    }
}
