package dev.changetreestats;

import com.intellij.dvcs.push.ui.CommitNode;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.ui.CheckboxTree;
import com.intellij.util.ui.tree.TreeModelAdapter;
import com.intellij.vcs.log.VcsFullCommitDetails;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JTree;
import javax.swing.event.TreeModelEvent;
import javax.swing.tree.TreeNode;

/** PushLog replaces the children of each repository independently. All row changes run on the EDT. */
final class PushBinding extends TreeModelAdapter {
    private final JTree tree;
    private final StatsSettings.Options options;
    private final PushCache cache;
    private final RendererBinding presentation;
    private final TreeCalculationQueue calculations;
    private final Map<TreeNode, Repository> repositories = new IdentityHashMap<>();
    private final Map<TreeNode, LineStats> rows = new IdentityHashMap<>();
    private final Map<TreeNode, LineStats> previous = new IdentityHashMap<>();

    PushBinding(Project project, JTree tree, StatsSettings.Options options, TreeCalculationQueue.Readers readers,
            PushCache cache) {
        this.tree = tree;
        this.options = options;
        this.cache = cache;
        presentation = new RendererBinding(tree, CheckboxTree.CheckboxTreeCellRenderer.class::isInstance,
                options, this::refreshAll);
        calculations = new TreeCalculationQueue(project, readers, ModalityState.stateForComponent(tree), this::publish);
        tree.getModel().addTreeModelListener(this);
        refreshAll();
    }

    @Override
    protected void process(TreeModelEvent event, EventType type) {
        // Checkboxes, selection and measured row widths never change the comparison.
        if (type == EventType.NodesChanged) {
            return;
        }
        var repo = repositories.get(event.getTreePath().getLastPathComponent());
        if (repo == null) {
            refreshAll();
            return;
        }
        repo.refresh();
        publish();
        calculations.start();
    }

    private void refreshAll() {
        if (!presentation.canDecorate()) {
            cancel();
            return;
        }
        var root = (TreeNode) tree.getModel().getRoot();
        repositories.values().removeIf(repo -> {
            if (repo.node.getParent() == root) {
                return false;
            }
            repo.cancel();
            rows.remove(repo.node);
            repo.nodes.forEach(rows::remove);
            return true;
        });
        // The installed renderer keeps the live map across root updates.
        if (repositories.isEmpty()) {
            presentation.update(rows);
        }
        for (int i = 0; i < root.getChildCount(); i++) {
            var node = root.getChildAt(i);
            repositories.computeIfAbsent(node, Repository::new).refresh();
        }
        publish();
        calculations.start();
    }

    private void publish() {
        presentation.rowsChanged(previous);
        previous.clear();
    }

    void updatePresentation() {
        if (presentation.refreshSettings()) {
            repositories.values().forEach(Repository::requestTotal);
            calculations.start();
        }
    }

    private void cancel() {
        repositories.values().forEach(Repository::cancel);
        repositories.clear();
        rows.clear();
        previous.clear();
        calculations.clear();
    }

    void close() {
        tree.getModel().removeTreeModelListener(this);
        cancel();
        presentation.close();
    }

    private final class Repository {
        private final TreeNode node;
        private final List<CommitNode> nodes = new ArrayList<>();
        private List<VcsFullCommitDetails> history = List.of();
        private boolean complete;
        private boolean totalRequested;
        private Map<VcsFullCommitDetails, LineStats> commitCounts = Map.of();
        private boolean needsRefresh;
        private TreeCalculationQueue.Read<PushStats> job;

        Repository(TreeNode node) {
            this.node = node;
        }

        void refresh() {
            nodes.forEach(rows::remove);
            nodes.clear();
            var commits = new ArrayList<VcsFullCommitDetails>(node.getChildCount());
            for (int i = 0; i < node.getChildCount(); i++) {
                if (node.getChildAt(i) instanceof CommitNode commit) {
                    var details = commit.getUserObject();
                    nodes.add(commit);
                    commits.add(details);
                    // Restore matching labels before Swing measures replacement nodes.
                    var counts = commitCounts.get(details);
                    if (counts != null) {
                        rows.put(commit, counts);
                    }
                }
            }
            // Links to more commits and loading errors make a repository total incomplete.
            boolean loaded = commits.size() == node.getChildCount();
            if (loaded != complete || !history.equals(commits)) {
                // Commit labels survive a target change. The net total belongs to one history.
                cancel();
                RowTotal.display(node, null, rows, previous);
                history = commits;
                complete = loaded;
                needsRefresh = true;
            }
            if (needsRefresh && job == null && !history.isEmpty()) {
                calculate(false);
            }
        }

        void requestTotal() {
            if (complete && !totalRequested && !history.isEmpty() && !rows.containsKey(node)) {
                cancel();
                calculate(false);
            }
        }

        private void calculate(boolean retry) {
            var commits = history;
            // A single commit already supplies the total. The renderer controls its visibility.
            boolean net = complete && (options.showFolderTotals || commits.size() == 1);
            totalRequested = net;
            job = calculations.add(progress -> PushStats.calculate(commits, net, cache, progress), (request, result) -> {
                if (request != job) {
                    return;
                }
                job = null;
                needsRefresh = result == null || result.unavailable();
                if (result == null) {
                    // Retry once without erasing any previously displayed counts.
                    if (!retry && request.interruptedByPlatform()) {
                        calculate(true);
                        calculations.start();
                    }
                    return;
                }
                commitCounts = result.commits();
                for (var commit : nodes) {
                    RowTotal.display(commit, commitCounts.get(commit.getUserObject()), rows, previous);
                }
                // A commit-only refresh leaves the hidden total for this history intact.
                if (net) {
                    RowTotal.display(node, result.total(), rows, previous);
                }
            });
        }

        void cancel() {
            if (job != null) {
                job.cancel();
                job = null;
            }
        }
    }
}
