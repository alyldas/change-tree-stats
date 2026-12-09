package dev.changetreestats;

import com.intellij.collaboration.ui.codereview.CodeReviewProgressRenderer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.openapi.vcs.changes.ui.ChangesTreeCellRenderer;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.swing.Timer;
import javax.swing.event.TreeModelEvent;
import javax.swing.event.TreeModelListener;
import javax.swing.tree.TreeModel;

/** Owns the calculation and renderer for one visible tree. Mutable fields belong to the EDT. */
final class TreeBinding implements TreeModelListener {
    private final ChangesTree tree;
    private final StatsView view;
    private final Timer debounce = new Timer(350, event -> calculate());
    private final RendererBinding presentation;
    private final PropertyChangeListener modelListener = this::modelReplaced;
    private final Set<String> changedPaths = new HashSet<>();

    private TreeSnapshot snapshot;
    private Map<ChangesBrowserNode<?>, LineStats> totals;
    private EmptyProgressIndicator job;

    TreeBinding(ChangesTree tree, StatsView view) {
        this.tree = tree;
        this.view = view;
        presentation = new RendererBinding(
                tree,
                cell -> cell instanceof ChangesTreeCellRenderer
                        || (view == StatsView.GITLAB_MERGE_REQUESTS && cell instanceof CodeReviewProgressRenderer));
        debounce.setRepeats(false);
        tree.addPropertyChangeListener("model", modelListener);
        if (tree.getModel() != null) {
            tree.getModel().addTreeModelListener(this);
        }
        refresh();
    }

    private void modelReplaced(PropertyChangeEvent event) {
        if (event.getOldValue() instanceof TreeModel oldModel) {
            oldModel.removeTreeModelListener(this);
        }
        if (event.getNewValue() instanceof TreeModel newModel) {
            newModel.addTreeModelListener(this);
        }
        refresh();
    }

    void fileChanged(String path) {
        if (snapshot != null && snapshot.includes(path)) {
            changedPaths.add(path);
            schedule();
        }
    }

    private void refresh() {
        snapshot = null;
        totals = null;
        changedPaths.clear();
        schedule();
    }

    private void schedule() {
        cancelJob();
        debounce.restart();
    }

    private void cancelJob() {
        if (job != null) {
            job.cancel();
        }
        job = null;
    }

    private void calculate() {
        if (tree.getModel() == null || !(tree.getModel().getRoot() instanceof ChangesBrowserNode<?> root)) {
            return;
        }
        if (snapshot == null) {
            snapshot = new TreeSnapshot(tree.getProject(), root, view);
        }
        TreeSnapshot input = snapshot;
        var previous = totals;
        var paths = Set.copyOf(changedPaths);
        EmptyProgressIndicator progress = new EmptyProgressIndicator();
        job = progress;
        var app = ApplicationManager.getApplication();
        Runnable countLines =
                () -> {
                    var result = input.calculate(progress, previous, paths);
                    app.invokeLater(() -> publish(progress, result), tree.getProject().getDisposed());
                };
        app.executeOnPooledThread(() -> ProgressManager.getInstance().runProcess(countLines, progress));
    }

    private void publish(EmptyProgressIndicator progress, Map<ChangesBrowserNode<?>, LineStats> result) {
        // A newer edit can arrive after the worker finishes but before the EDT runs this callback.
        if (job != progress) {
            return;
        }
        totals = result;
        changedPaths.clear();
        updatePresentation();
    }

    void updatePresentation() {
        if (totals != null) {
            presentation.update(totals, StatsSettings.options());
        }
    }

    void close() {
        debounce.stop();
        cancelJob();
        tree.removePropertyChangeListener("model", modelListener);
        presentation.close();
        if (tree.getModel() != null) {
            tree.getModel().removeTreeModelListener(this);
        }
    }

    @Override
    public void treeNodesChanged(TreeModelEvent event) {
        refresh();
    }

    @Override
    public void treeNodesInserted(TreeModelEvent event) {
        refresh();
    }

    @Override
    public void treeNodesRemoved(TreeModelEvent event) {
        refresh();
    }

    @Override
    public void treeStructureChanged(TreeModelEvent event) {
        refresh();
    }
}
