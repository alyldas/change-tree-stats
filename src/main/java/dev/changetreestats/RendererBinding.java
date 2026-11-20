package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.Map;
import java.util.function.Predicate;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.TreeCellRenderer;

/** Share the Swing renderer slot with the IDE and other plugins. All calls run on the EDT. */
final class RendererBinding implements PropertyChangeListener {
    private final JTree tree;
    private final Predicate<TreeCellRenderer> isNative;
    private Map<ChangesBrowserNode<?>, LineStats> totals;
    private StatsSettings.Options options;
    private StatsRenderer installed;
    private boolean closed;

    RendererBinding(JTree tree, Predicate<TreeCellRenderer> isNative) {
        this.tree = tree;
        this.isNative = isNative;
        tree.addPropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, this);
    }

    void update(Map<ChangesBrowserNode<?>, LineStats> totals, StatsSettings.Options options) {
        this.totals = totals;
        this.options = options;
        install();
    }

    private void install() {
        if (closed || totals == null) {
            return;
        }
        TreeCellRenderer current = tree.getCellRenderer();
        // Always unwrap our own renderer before installing its replacement.
        TreeCellRenderer base = current instanceof StatsRenderer previous ? previous.delegate : current;
        if (!isNative.test(base)) {
            return;
        }
        // A new renderer invalidates Swing's cached row widths.
        installed =
                new StatsRenderer(
                        base,
                        totals,
                        options.showFolderTotals,
                        options.showZeroCounts,
                        LineColors.from(options));
        tree.setCellRenderer(installed);
    }

    @Override
    public void propertyChange(PropertyChangeEvent event) {
        TreeCellRenderer current = tree.getCellRenderer();
        if (current == installed) {
            return;
        }
        if (installed != null) {
            // Another plugin may keep delegating to this object after taking over.
            installed.release();
            installed = null;
        }
        if (current instanceof StatsRenderer || isNative.test(current)) {
            // Let every listener finish handling the replacement before touching the slot.
            SwingUtilities.invokeLater(
                    () -> {
                        if (!closed && tree.getCellRenderer() == current) {
                            install();
                        }
                    });
        }
    }

    void close() {
        closed = true;
        tree.removePropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, this);
        totals = null;
        if (installed != null) {
            installed.release();
            if (tree.getCellRenderer() == installed) {
                tree.setCellRenderer(installed.delegate);
            }
            installed = null;
        }
    }
}
