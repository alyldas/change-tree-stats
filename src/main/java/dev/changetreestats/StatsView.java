package dev.changetreestats;

import com.intellij.dvcs.ui.CompareBranchesDiffPanel;
import com.intellij.ide.DataManager;
import com.intellij.openapi.vcs.changes.savedPatches.SavedPatchesChangesBrowser;
import com.intellij.openapi.vcs.changes.shelf.ShelvedChangesViewManager;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.openapi.wm.ToolWindowId;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.vcs.log.ui.frame.VcsLogChangesBrowser;
import git4idea.index.ui.GitStageTree;
import javax.swing.SwingUtilities;

/** Locations available in Settings. Tool windows and dialogs sometimes contain the same tree class. */
public enum StatsView {
    COMMIT("Commit"),
    COMPARE("Branch comparisons"),
    LOG("Git Log"),
    STAGING("Git staging area"),
    SHELF("Shelf and Stashes"),
    OTHER("Other VCS change trees"),
    PROJECT("Project");

    final String label;

    StatsView(String label) {
        this.label = label;
    }

    static StatsView forTree(ChangesTree tree) {
        if (tree instanceof GitStageTree) {
            return STAGING;
        }
        if (SwingUtilities.getAncestorOfClass(CompareBranchesDiffPanel.class, tree) != null) {
            return COMPARE;
        }
        if (SwingUtilities.getAncestorOfClass(VcsLogChangesBrowser.class, tree) != null) {
            return LOG;
        }
        if (SwingUtilities.getAncestorOfClass(SavedPatchesChangesBrowser.class, tree) != null) {
            return SHELF;
        }
        var context = DataManager.getInstance().getDataContext(tree);
        if (ShelvedChangesViewManager.SHELVED_CHANGES_TREE.getData(context) == tree) {
            return SHELF;
        }
        var commit = ToolWindowManager.getInstance(tree.getProject()).getToolWindow(ToolWindowId.COMMIT);
        if (commit != null
                && commit.isVisible()
                && SwingUtilities.isDescendingFrom(tree, commit.getComponent())) {
            return COMMIT;
        }
        return OTHER;
    }
}
