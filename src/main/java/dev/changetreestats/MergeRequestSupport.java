package dev.changetreestats;

import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.Change;
import javax.swing.tree.TreeCellRenderer;

/** Implemented by the optional GitLab module. */
public interface MergeRequestSupport {
    ExtensionPointName<MergeRequestSupport> EP =
            ExtensionPointName.create("dev.changetreestats.mergeRequestSupport");

    static MergeRequestSupport forView(StatsView view) {
        if (view != StatsView.GITLAB_MERGE_REQUESTS) {
            return null;
        }
        var extensions = EP.getExtensionList();
        return extensions.isEmpty() ? null : extensions.getFirst();
    }

    boolean isReviewRenderer(TreeCellRenderer renderer);

    Change resolveChange(Object nodeValue, Project project);
}
