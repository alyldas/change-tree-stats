package dev.changetreestats;

import com.intellij.collaboration.util.RefComparisonChange;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeViewDiffRequestProcessor;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.savedPatches.SavedPatchesProvider;
import com.intellij.openapi.vcs.changes.shelf.ShelvedChange;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcsUtil.VcsUtil;
import git4idea.changes.GitBranchComparisonResultKt;
import git4idea.index.ContentVersion;
import git4idea.index.GitStageDiffUtilKt;
import git4idea.index.ui.GitFileStatusNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Captures Swing nodes on the EDT. Background calculations use them only as map keys. */
final class TreeSnapshot {
    private record Entry(
            ChangesBrowserNode<?> node,
            int parentIndex,
            boolean leaf,
            ContentRevision before,
            ContentRevision after,
            ShelvedChange shelf) {
        boolean canReuse(Set<String> changedPaths) {
            return leaf && !changed(before, changedPaths) && !changed(after, changedPaths);
        }

        private static boolean changed(ContentRevision revision, Set<String> paths) {
            return revision instanceof CurrentContentRevision && paths.contains(revision.getFile().getPath());
        }
    }

    private final Project project;
    private final StatsView view;
    private final List<Entry> entries = new ArrayList<>();
    private final Set<String> localPaths = new HashSet<>();

    TreeSnapshot(Project project, ChangesBrowserNode<?> root, StatsView view) {
        this.project = project;
        this.view = view;
        capture(root, -1, false);
    }

    boolean includes(String path) {
        return localPaths.contains(path);
    }

    private void capture(ChangesBrowserNode<?> node, int parentIndex, boolean insideUnversionedGroup) {
        Object value = node.getUserObject();
        boolean unversioned = insideUnversionedGroup || value == ChangesBrowserNode.UNVERSIONED_FILES_TAG;
        Object payload = value instanceof ChangeViewDiffRequestProcessor.Wrapper wrapper
                ? wrapper.getUserObject() : value;
        ShelvedChange shelf = payload instanceof ShelvedChange shelved ? shelved : null;
        Change change = shelf == null ? resolveChange(value) : null;
        ContentRevision before = change == null ? null : change.getBeforeRevision();
        ContentRevision after = change == null ? null : change.getAfterRevision();
        if (change == null && unversioned && node.isLeaf()) {
            after = unversionedFile(value);
        }

        rememberLocalPath(before);
        rememberLocalPath(after);
        int index = entries.size();
        entries.add(new Entry(node, parentIndex, node.isLeaf(), before, after, shelf));
        for (int i = 0; i < node.getChildCount(); i++) {
            if (node.getChildAt(i) instanceof ChangesBrowserNode<?> child) {
                capture(child, index, unversioned);
            }
        }
    }

    private static ContentRevision unversionedFile(Object value) {
        FilePath path =
                switch (value) {
                    case VirtualFile file -> VcsUtil.getFilePath(file);
                    case FilePath file -> file;
                    case null, default -> null;
                };
        return path == null || path.isDirectory() ? null : CurrentContentRevision.create(path);
    }

    private Change resolveChange(Object value) {
        if (value instanceof Change change) {
            return change;
        }
        if (view == StatsView.GITLAB_MERGE_REQUESTS && value instanceof RefComparisonChange reviewChange) {
            return GitBranchComparisonResultKt.createVcsChange(reviewChange, project);
        }
        if (value instanceof GitFileStatusNode file) {
            // The index is the right side of a staged diff and the left side of an unstaged diff.
            return switch (file.getKind()) {
                case STAGED ->
                        GitStageDiffUtilKt.createChange(
                                project,
                                file.getRoot(),
                                file.getStatus(),
                                ContentVersion.HEAD,
                                ContentVersion.STAGED);
                case UNSTAGED, UNTRACKED ->
                        GitStageDiffUtilKt.createChange(
                                project,
                                file.getRoot(),
                                file.getStatus(),
                                ContentVersion.STAGED,
                                ContentVersion.LOCAL);
                default -> null;
            };
        }
        if (value instanceof SavedPatchesProvider.ChangeObject saved) {
            return saved.asChange();
        }
        return null;
    }

    private void rememberLocalPath(ContentRevision revision) {
        if (revision instanceof CurrentContentRevision) {
            localPaths.add(revision.getFile().getPath());
        }
    }

    Map<ChangesBrowserNode<?>, LineStats> calculate(
            ProgressIndicator progress,
            Map<ChangesBrowserNode<?>, LineStats> previous,
            Set<String> changedPaths) {
        Map<ChangesBrowserNode<?>, LineStats> totals = new IdentityHashMap<>();
        var shelves = new ShelfPatches(project, progress);

        // Parents precede their children in the snapshot. Walk backwards so each folder
        // receives the complete total from each child, including collapsed descendants.
        for (int i = entries.size() - 1; i >= 0; i--) {
            progress.checkCanceled();
            Entry entry = entries.get(i);
            LineStats own = statsFor(entry, previous, changedPaths, shelves);
            if (own != null) {
                totals.merge(entry.node(), own, LineStats::plus);
            }

            LineStats subtotal = totals.get(entry.node());
            if (subtotal != null && entry.parentIndex() >= 0) {
                var parent = entries.get(entry.parentIndex()).node();
                totals.merge(parent, subtotal, LineStats::plus);
            }
        }
        return Collections.unmodifiableMap(totals);
    }

    private static LineStats statsFor(
            Entry entry,
            Map<ChangesBrowserNode<?>, LineStats> previous,
            Set<String> changedPaths,
            ShelfPatches shelves) {
        if (previous != null && entry.canReuse(changedPaths)) {
            return previous.get(entry.node());
        }
        if (entry.shelf() != null) {
            return shelves.statsFor(entry.shelf());
        }
        return RevisionStats.compare(entry.before(), entry.after());
    }
}
