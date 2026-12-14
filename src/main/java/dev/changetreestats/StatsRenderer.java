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
    private LineStyle style;
    private Component lastCell;
    private SimpleColoredComponent label;

    StatsRenderer(
            TreeCellRenderer delegate,
            Map<ChangesBrowserNode<?>, LineStats> totals,
            LineStyle style) {
        this.delegate = delegate;
        this.totals = totals;
        this.style = style;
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
        if (!style.visible(stats, leaf) || !(cell instanceof JComponent component)) {
            return cell;
        }

        // Swing usually reuses the same cell. Locate its text component only when it changes.
        if (cell != lastCell) {
            lastCell = cell;
            label = cell instanceof SimpleColoredComponent text
                    ? text : UIUtil.findComponentOfType(component, SimpleColoredComponent.class);
        }
        if (label != null) {
            style.append(stats, label::append);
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

    boolean update(Map<ChangesBrowserNode<?>, LineStats> next, LineStyle nextStyle) {
        boolean layoutChanged = style.showFolderTotals() != nextStyle.showFolderTotals()
                || style.showZeroCounts() != nextStyle.showZeroCounts();
        totals = next;
        style = nextStyle;
        return layoutChanged;
    }

    boolean sameCounts(Map<ChangesBrowserNode<?>, LineStats> next) {
        if (next == totals) {
            return true;
        }
        // The maps use node identity, but equal line totals have the same display width.
        return next.size() == totals.size()
                && next.entrySet().stream().allMatch(entry -> entry.getValue().equals(totals.get(entry.getKey())));
    }
}
