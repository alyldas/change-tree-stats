package dev.changetreestats;

import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.util.ui.UIUtil;
import java.awt.Component;
import java.util.Map;
import javax.swing.JComponent;
import javax.swing.JTree;
import javax.swing.tree.TreeCellRenderer;

/** Appends counts to the label prepared by the native renderer, preserving icons and checkboxes. */
final class StatsRenderer implements TreeCellRenderer {
    final TreeCellRenderer delegate;
    private Map<ChangesBrowserNode<?>, LineStats> totals;
    private boolean showFolderTotals;
    private boolean showZeroCounts;
    private LineColors colors;
    private Component lastCell;
    private SimpleColoredComponent label;

    StatsRenderer(
            TreeCellRenderer delegate,
            Map<ChangesBrowserNode<?>, LineStats> totals,
            boolean showFolderTotals,
            boolean showZeroCounts,
            LineColors colors) {
        this.delegate = delegate;
        this.totals = totals;
        this.showFolderTotals = showFolderTotals;
        this.showZeroCounts = showZeroCounts;
        this.colors = colors;
    }

    @Override
    public Component getTreeCellRendererComponent(
            JTree tree,
            Object node,
            boolean selected,
            boolean expanded,
            boolean leaf,
            int row,
            boolean focused) {
        Component cell =
                delegate.getTreeCellRendererComponent(tree, node, selected, expanded, leaf, row, focused);
        LineStats stats = totals.get(node);
        if (stats == null || (!showFolderTotals && !leaf)) {
            return cell;
        }

        // Swing usually reuses the same cell. Locate its text component only when it changes.
        if (cell != lastCell && cell instanceof JComponent component) {
            lastCell = cell;
            label =
                    cell instanceof SimpleColoredComponent text
                            ? text
                            : UIUtil.findComponentOfType(component, SimpleColoredComponent.class);
        }
        if (cell == lastCell && label != null) {
            stats.appendTo(label::append, colors, showZeroCounts);
        }
        return cell;
    }

    Map<ChangesBrowserNode<?>, LineStats> rows() {
        return totals;
    }

    void release() {
        totals = Map.of();
        lastCell = null;
        label = null;
    }

    boolean update(Map<ChangesBrowserNode<?>, LineStats> next, StatsSettings.Options options, LineColors colors) {
        boolean layoutChanged = showFolderTotals != options.showFolderTotals
                || showZeroCounts != options.showZeroCounts || !sameCounts(next);
        totals = next;
        showFolderTotals = options.showFolderTotals;
        showZeroCounts = options.showZeroCounts;
        this.colors = colors;
        return layoutChanged;
    }

    private boolean sameCounts(Map<ChangesBrowserNode<?>, LineStats> next) {
        if (next == totals) {
            return true;
        }
        // The maps use node identity, but equal line totals have the same display width.
        return next.size() == totals.size()
                && next.entrySet().stream().allMatch(entry -> entry.getValue().equals(totals.get(entry.getKey())));
    }
}
