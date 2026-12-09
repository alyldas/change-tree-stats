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
import javax.swing.SwingUtilities;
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
    private Map<TreeSnapshot.FileKey, LineStats> lastFiles;
    private EmptyProgressIndicator job;
    private boolean modelRefreshQueued;

    TreeBinding(ChangesTree tree, StatsView view, Map<TreeSnapshot.FileKey, LineStats> lastFiles) {
        this.tree = tree;
        this.view = view;
        this.lastFiles = lastFiles;
        presentation = new RendererBinding(
                tree,
                cell -> cell instanceof ChangesTreeCellRenderer
                        || (view == StatsView.GITLAB_MERGE_REQUESTS && cell instanceof CodeReviewProgressRenderer),
                () -> refresh(true));
        debounce.setRepeats(false);
        tree.addPropertyChangeListener("model", modelListener);
        if (tree.getModel() != null) {
            tree.getModel().addTreeModelListener(this);
        }
        refresh(true);
    }

    private void modelReplaced(PropertyChangeEvent event) {
        if (event.getOldValue() instanceof TreeModel oldModel) {
            oldModel.removeTreeModelListener(this);
        }
        if (event.getNewValue() instanceof TreeModel newModel) {
            newModel.addTreeModelListener(this);
        }
        refresh(true);
    }

    void fileChanged(String path) {
        if (snapshot != null && snapshot.includes(path)) {
            changedPaths.add(path);
            schedule(debounce.getDelay());
        }
    }

    private void refresh(boolean immediate) {
        modelRefreshQueued = false;
        snapshot = null;
        totals = null;
        changedPaths.clear();
        TreeModel model = tree.getModel();
        if (!presentation.canDecorate() || model == null || !(model.getRoot() instanceof ChangesBrowserNode<?> root)) {
            debounce.stop();
            cancelJob();
            return;
        }
        snapshot = new TreeSnapshot(tree.getProject(), root, view);
        updatePresentation();
        schedule(immediate ? 0 : debounce.getDelay());
    }

    private void queueModelRefresh() {
        if (modelRefreshQueued || !presentation.canDecorate()) {
            return;
        }
        cancelJob();
        modelRefreshQueued = true;
        SwingUtilities.invokeLater(() -> {
            if (modelRefreshQueued) {
                refresh(false);
            }
        });
    }

    private void schedule(int delay) {
        cancelJob();
        debounce.setInitialDelay(delay);
        debounce.restart();
    }

    private void cancelJob() {
        if (job != null) {
            job.cancel();
        }
        job = null;
    }

    private void calculate() {
        if (snapshot == null || !presentation.canDecorate()) {
            return;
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

    private void publish(EmptyProgressIndicator progress, TreeSnapshot.Counts result) {
        // A newer edit can arrive after the worker finishes but before the EDT runs this callback.
        if (job != progress) {
            return;
        }
        totals = result.rows();
        // The IDE can install an empty loading model between two versions of the same tree.
        if (!result.files().isEmpty()) {
            lastFiles = result.files();
        }
        changedPaths.clear();
        updatePresentation();
    }

    void updatePresentation() {
        if (totals != null) {
            presentation.update(totals, StatsSettings.options());
        } else if (snapshot != null && !lastFiles.isEmpty()) {
            presentation.update(snapshot.restore(lastFiles), StatsSettings.options());
        }
    }

    Map<TreeSnapshot.FileKey, LineStats> close() {
        modelRefreshQueued = false;
        debounce.stop();
        cancelJob();
        tree.removePropertyChangeListener("model", modelListener);
        presentation.close();
        if (tree.getModel() != null) {
            tree.getModel().removeTreeModelListener(this);
        }
        return lastFiles;
    }

    @Override
    public void treeNodesChanged(TreeModelEvent event) {
        queueModelRefresh();
    }

    @Override
    public void treeNodesInserted(TreeModelEvent event) {
        queueModelRefresh();
    }

    @Override
    public void treeNodesRemoved(TreeModelEvent event) {
        queueModelRefresh();
    }

    @Override
    public void treeStructureChanged(TreeModelEvent event) {
        refresh(false);
    }
}
