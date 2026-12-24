package dev.changetreestats;

import com.intellij.dvcs.ui.CompareBranchesDiffPanel;
import com.intellij.ide.DataManager;
import com.intellij.openapi.vcs.changes.shelf.ShelvedChangesViewManager;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.openapi.vcs.changes.ui.ChangesTreeCellRenderer;
import com.intellij.openapi.vcs.changes.ui.ChangesViewContentManager;
import com.intellij.openapi.wm.ToolWindowId;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.vcs.log.VcsLogDataKeys;
import git4idea.index.ui.GitStageTree;
import git4idea.stash.ui.GitStashContentProvider;
import javax.swing.SwingUtilities;
import javax.swing.tree.TreeCellRenderer;

/** Locations available in Settings. Tool windows and dialogs sometimes contain the same tree class. */
public enum StatsView {
    COMMIT("Commit"),
    COMPARE("Branch comparisons"),
    LOG("Git Log"),
    STAGING("Git staging area"),
    SHELF("Shelf and Stashes"),
    GITLAB_MERGE_REQUESTS("GitLab Merge Requests"),
    PUSH_COMMITS("Push — Commits"),
    PUSH_FILES("Push — Files"),
    OTHER("Other VCS change trees"),
    PROJECT("Project");

    final String label;

    StatsView(String label) {
        this.label = label;
    }

    boolean acceptsRenderer(TreeCellRenderer renderer) {
        if (renderer instanceof ChangesTreeCellRenderer) {
            return true;
        }
        var review = MergeRequestSupport.forView(this);
        return review != null && review.isReviewRenderer(renderer);
    }

    static StatsView forTree(ChangesTree tree) {
        if (tree instanceof GitStageTree) {
            return STAGING;
        }
        if (SwingUtilities.getAncestorOfClass(CompareBranchesDiffPanel.class, tree) != null) {
            return COMPARE;
        }
        var context = DataManager.getInstance().getDataContext(tree);
        if (VcsLogDataKeys.VCS_LOG_UI.getData(context) != null) {
            return LOG;
        }
        if (ShelvedChangesViewManager.SHELVED_CHANGES_TREE.getData(context) == tree) {
            return SHELF;
        }
        var stashes = ChangesViewContentManager.getInstance(tree.getProject())
                .findContent(GitStashContentProvider.TAB_NAME);
        if (stashes != null && SwingUtilities.isDescendingFrom(tree, stashes.getComponent())) {
            return SHELF;
        }
        var windows = ToolWindowManager.getInstance(tree.getProject());
        if (containsTree(windows, "Merge Requests", tree) && MergeRequestSupport.EP.hasAnyExtensions()) {
            return GITLAB_MERGE_REQUESTS;
        }
        if (containsTree(windows, ToolWindowId.COMMIT, tree)) {
            return COMMIT;
        }
        return OTHER;
    }

    private static boolean containsTree(ToolWindowManager manager, String id, ChangesTree tree) {
        var window = manager.getToolWindow(id);
        return window != null && SwingUtilities.isDescendingFrom(tree, window.getComponent());
    }
}
