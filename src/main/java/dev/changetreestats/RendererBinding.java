package dev.changetreestats;

import java.awt.FontMetrics;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import javax.swing.JTree;
import javax.swing.event.TreeModelEvent;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeCellRenderer;
import javax.swing.tree.TreeNode;

/** Share the Swing renderer slot with the IDE and other plugins. All calls run on the EDT. */
final class RendererBinding implements PropertyChangeListener {
    // DefaultTreeModel searches for each child's index. Bound the work on a large update.
    private static final int MAX_ROW_EVENTS = 32;

    private final JTree tree;
    private final Predicate<TreeCellRenderer> isNative;
    private final Runnable rendererChanged;
    private final StatsSettings.Options options;
    private LineStyle style;
    private StatsRenderer installed;
    private TreeNode resizing;
    private boolean closed;

    RendererBinding(
            JTree tree,
            Predicate<TreeCellRenderer> isNative,
            StatsSettings.Options options,
            Runnable rendererChanged) {
        this.options = options;
        this.tree = tree;
        this.isNative = isNative;
        this.rendererChanged = rendererChanged;
        tree.addPropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, this);
    }

    boolean canDecorate() {
        var current = tree.getCellRenderer();
        return (installed != null && current == installed) || isNative.test(current);
    }

    // Only enabling previously hidden totals may require additional comparisons.
    boolean refreshSettings() {
        var before = style;
        if (installed != null) {
            update(installed.rows(), false);
        }
        return before != null && !before.showFolderTotals() && style.showFolderTotals();
    }

    void preview(Map<? extends TreeNode, LineStats> rows) {
        if (installed != null && installed.sameCounts(rows)) {
            installed.update(rows, style);
            tree.repaint();
        } else if (installed != null || !rows.isEmpty()) {
            update(rows, true);
        }
    }

    void childrenChanged(TreePreview preview) {
        if (installed == null) {
            preview(preview.rows());
            return;
        }
        // Swing measures new children. The end of the batch repaints same-width totals.
        resizeChangedRows(preview.previous(), false);
    }

    private boolean needsResize(TreeNode node, LineStats before, LineStats after, FontMetrics metrics) {
        if (Objects.equals(before, after)) {
            return false;
        }
        boolean leaf = node.isLeaf();
        boolean visible = style.visible(after, leaf);
        if (style.visible(before, leaf) != visible) {
            return true;
        }
        return visible && (!sameWidth(metrics, before.added(), after.added())
                || !sameWidth(metrics, before.deleted(), after.deleted()));
    }

    private boolean sameWidth(FontMetrics metrics, long before, long after) {
        if (before == after) {
            return true;
        }
        if (!style.showZeroCounts() && (before == 0 || after == 0)) {
            return false;
        }
        return metrics.stringWidth(Long.toString(before)) == metrics.stringWidth(Long.toString(after));
    }

    void update(Map<? extends TreeNode, LineStats> totals) {
        update(totals, false);
    }

    boolean isResize(TreeModelEvent event, Object[] children) {
        if (resizing == null) {
            return false;
        }
        if (children == null || children.length == 0) {
            return event.getTreePath().getLastPathComponent() == resizing;
        }
        return children.length == 1 && children[0] == resizing;
    }

    void rowsChanged(Map<? extends TreeNode, LineStats> previous) {
        if (installed != null && !previous.isEmpty()) {
            resizeChangedRows(previous, false);
            tree.repaint();
        }
    }

    private void resizeChangedRows(Map<? extends TreeNode, LineStats> previous, boolean full) {
        var totals = installed.rows();
        if (previous == totals) {
            return;
        }
        var metrics = tree.getFontMetrics(tree.getFont());
        List<TreeNode> rows = new ArrayList<>();
        int retained = 0;
        for (var entry : previous.entrySet()) {
            var node = entry.getKey();
            var after = totals.get(node);
            if (after != null) {
                retained++;
            }
            if (needsResize(node, entry.getValue(), after, metrics)) {
                rows.add(node);
                if (rows.size() > MAX_ROW_EVENTS) {
                    break;
                }
            }
        }
        // Incremental updates already include new rows with a null previous value.
        if (full && retained < totals.size() && rows.size() <= MAX_ROW_EVENTS) {
            for (var entry : totals.entrySet()) {
                var node = entry.getKey();
                if (!previous.containsKey(node) && style.visible(entry.getValue(), node.isLeaf())) {
                    rows.add(node);
                    if (rows.size() > MAX_ROW_EVENTS) {
                        break;
                    }
                }
            }
        }
        resizeRows(rows);
    }

    private void resizeRows(List<TreeNode> rows) {
        if (rows.isEmpty()) {
            return;
        }
        if (rows.size() > MAX_ROW_EVENTS || !(tree.getModel() instanceof DefaultTreeModel model)) {
            update(installed.rows(), true);
            return;
        }
        // Invalidate only the measured widths of the affected rows in Swing's layout cache.
        try {
            for (var node : rows) {
                resizing = node;
                model.nodeChanged(node);
            }
        } finally {
            resizing = null;
        }
    }

    private void update(Map<? extends TreeNode, LineStats> totals, boolean resetLayout) {
        if (closed || !canDecorate()) {
            return;
        }
        style = LineStyle.from(options, style);
        if (installed != null && !resetLayout) {
            var previous = installed.rows();
            if (!installed.update(totals, style)) {
                resizeChangedRows(previous, true);
                tree.repaint();
                return;
            }
        }

        // Replacing the wrapper invalidates Swing's cached widths in one operation.
        var current = tree.getCellRenderer();
        var base = current instanceof StatsRenderer previous ? previous.delegate : current;
        if (installed != null) {
            installed.release();
        }
        installed = new StatsRenderer(base, totals, style);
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
            var rows = installed.rows();
            installed.release();
            installed = null;
            if (isNative.test(current)) {
                // A native renderer swap needs the existing counts before the first paint.
                update(rows);
                return;
            }
        }
        rendererChanged.run();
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
