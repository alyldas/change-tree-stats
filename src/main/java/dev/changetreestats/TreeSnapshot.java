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
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Captures Swing nodes on the EDT. Background calculations use them only as map keys. */
final class TreeSnapshot {
    record FileKey(RevisionPair revisions, ShelvedChange shelf) {
        static FileKey of(ContentRevision before, ContentRevision after, ShelvedChange shelf) {
            if (shelf != null) {
                return new FileKey(null, shelf);
            }
            return before == null && after == null ? null : new FileKey(RevisionPair.of(before, after), null);
        }
    }

    private record Entry(
            ChangesBrowserNode<?> node,
            int parentIndex,
            boolean leaf,
            ContentRevision before,
            ContentRevision after,
            FileKey key) {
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
        entries.add(new Entry(node, parentIndex, node.isLeaf(), before, after, FileKey.of(before, after, shelf)));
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

    record Counts(Map<ChangesBrowserNode<?>, LineStats> rows, Map<FileKey, LineStats> files) {}

    Counts calculate(
            ProgressIndicator progress,
            Map<ChangesBrowserNode<?>, LineStats> previous,
            Set<String> changedPaths) {
        var shelves = new ShelfPatches(project, progress);
        Map<FileKey, LineStats> files = new HashMap<>();
        Map<ChangesBrowserNode<?>, LineStats> rows = new IdentityHashMap<>();
        for (Entry entry : entries) {
            progress.checkCanceled();
            if (entry.key() == null) {
                continue;
            }
            LineStats count = statsFor(entry, previous, changedPaths, shelves);
            files.put(entry.key(), count);
            if (count != null) {
                rows.put(entry.node(), count);
            }
        }
        return new Counts(folderTotals(rows, null), Collections.unmodifiableMap(files));
    }

    Map<ChangesBrowserNode<?>, LineStats> restore(Map<FileKey, LineStats> files) {
        Map<ChangesBrowserNode<?>, LineStats> rows = new IdentityHashMap<>();
        boolean[] missing = new boolean[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.key() == null) {
                continue;
            }
            LineStats count = files.get(entry.key());
            if (count != null) {
                rows.put(entry.node(), count);
            } else {
                // A known skipped file contributes zero. An unknown one makes its folder incomplete.
                missing[i] = !files.containsKey(entry.key());
            }
        }
        return folderTotals(rows, missing);
    }

    private Map<ChangesBrowserNode<?>, LineStats> folderTotals(
            Map<ChangesBrowserNode<?>, LineStats> totals, boolean[] missing) {
        // Parents precede their children in the snapshot. Walk backwards so each folder
        // receives the complete total from each child, including collapsed descendants.
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            if (missing != null && missing[i]) {
                totals.remove(entry.node());
                if (entry.parentIndex() >= 0) {
                    missing[entry.parentIndex()] = true;
                }
                continue;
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
        if (entry.key().shelf() != null) {
            return shelves.statsFor(entry.key().shelf());
        }
        return RevisionStats.compare(entry.before(), entry.after());
    }
}
