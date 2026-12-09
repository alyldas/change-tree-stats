package dev.changetreestats.gitlab;

import com.intellij.collaboration.ui.codereview.CodeReviewProgressRenderer;
import com.intellij.collaboration.util.RefComparisonChange;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.Change;
import dev.changetreestats.MergeRequestSupport;
import git4idea.changes.GitBranchComparisonResultKt;
import javax.swing.tree.TreeCellRenderer;

public final class GitLabMergeRequestSupport implements MergeRequestSupport {
    @Override
    public boolean isReviewRenderer(TreeCellRenderer renderer) {
        return renderer instanceof CodeReviewProgressRenderer;
    }

    @Override
    public Change resolveChange(Object nodeValue, Project project) {
        return nodeValue instanceof RefComparisonChange change
                ? GitBranchComparisonResultKt.createVcsChange(change, project) : null;
    }
}
