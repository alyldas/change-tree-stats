package dev.changetreestats;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.openapi.vfs.VirtualFile;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** Restores only unambiguous rows before Swing measures the new model. No content reads. */
final class TreePreview {
    private final Project project;
    private final StatsView view;
    private final MergeRequestSupport review;
    private final Map<TreeChange.Key, RevisionStats> files;
    private final PushCache pushCache;
    private final Map<TreeChange.Key, Branch> matches;
    private final ChangesBrowserNode<?> root;
    private final Map<ChangesBrowserNode<?>, Branch> branches;
    private final Map<ChangesBrowserNode<?>, LineStats> rows;
    private final Map<ChangesBrowserNode<?>, LineStats> previous = new IdentityHashMap<>();
    private int batch;

    TreePreview(
            Project project, ChangesBrowserNode<?> root, StatsView view, Map<TreeChange.Key, RevisionStats> files) {
        this(project, root, view, files, null);
    }

    TreePreview(Project project, ChangesBrowserNode<?> root, StatsView view,
            Map<TreeChange.Key, RevisionStats> files, PushCache pushCache) {
        this.project = project;
        this.view = view;
        this.review = MergeRequestSupport.forView(view);
        this.files = files;
        this.pushCache = pushCache;
        this.root = root;
        int size = root.getChildCount() + 1;
        branches = new IdentityHashMap<>(size);
        matches = HashMap.newHashMap(pushCache == null ? Math.min(size, files.size()) : size);
        rows = new IdentityHashMap<>(Math.min(size, files.size()));
        visit(root, false);
    }

    Map<ChangesBrowserNode<?>, LineStats> rows() {
        return rows;
    }

    Map<ChangesBrowserNode<?>, LineStats> previous() {
        return previous;
    }

    TreeSnapshot snapshot() {
        // Freeze the final Swing order, reusing comparisons already resolved for the first paint.
        return new TreeSnapshot(project, root, view, branches.size(), (node, unversioned) -> {
            var branch = branches.get(node);
            return branch == null ? TreeChange.from(node.getUserObject(), project, unversioned, review) : branch.file;
        });
    }

    boolean changeChildren(ChangesBrowserNode<?> parent, Object[] children, boolean inserted) {
        Branch branch = branches.get(parent);
        if (branch == null || children == null) {
            return false;
        }
        // Unversioned file paths have a comparison only while they are leaves.
        if (branch.unversioned && (inserted ? parent.getChildCount() == children.length : parent.isLeaf())
                && (parent.getUserObject() instanceof FilePath || parent.getUserObject() instanceof VirtualFile)) {
            return false;
        }
        previous.clear();
        batch++;
        for (Object value : children) {
            if (value instanceof ChangesBrowserNode<?> child) {
                if (inserted) {
                    branch.attach(visit(child, branch.unversioned));
                } else {
                    Branch removed = branches.get(child);
                    if (removed == null || removed.parent != branch) {
                        return false;
                    }
                    removed.parent = null;
                    branch.propagate(removed.negated());
                    forget(child);
                }
            }
        }
        return true;
    }

    private Branch visit(ChangesBrowserNode<?> node, boolean unversioned) {
        Object value = node.getUserObject();
        unversioned |= value == ChangesBrowserNode.UNVERSIONED_FILES_TAG;
        var file = TreeChange.from(value, project, unversioned && node.isLeaf(), review);
        var branch = new Branch(node, file, unversioned);
        branches.put(node, branch);
        if (file != null) {
            match(branch);
            branch.display();
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (node.getChildAt(i) instanceof ChangesBrowserNode<?> child) {
                branch.attach(visit(child, unversioned));
            }
        }
        return branch;
    }

    private void match(Branch branch) {
        var key = branch.file.key();
        var first = matches.getOrDefault(key, branch);
        if (first == branch) {
            var result = files.get(key);
            if (pushCache != null && (result == null || result.status() == RevisionStats.Status.UNAVAILABLE)) {
                result = pushCache.preview(key);
            }
            if (result != null && !result.awaitingCounts(view)) {
                matches.put(key, branch);
                branch.own = result.counts();
                branch.addFile(branch.own, false);
                return;
            }
            // A shared read may finish between model events. Keep a miss for this batch.
            if (pushCache != null) {
                matches.put(key, null);
            }
        } else if (first != null) {
            if (first.duplicates == null) {
                first.replaceFile(first.own, null, 1);
                first.duplicates = new HashSet<>();
                first.duplicates.add(first);
            }
            first.duplicates.add(branch);
        }
        branch.addFile(null, true);
    }

    private void unmatch(Branch branch) {
        var key = branch.file.key();
        var first = matches.get(key);
        if (first == null) {
            return;
        }
        var group = first.duplicates;
        if (group == null) {
            matches.remove(key);
            return;
        }
        group.remove(branch);
        if (branch == first) {
            first = group.iterator().next();
            first.own = branch.own;
            first.duplicates = group;
            matches.put(key, first);
        }
        if (group.size() == 1) {
            first.duplicates = null;
            first.replaceFile(null, first.own, -1);
        }
    }

    private void forget(ChangesBrowserNode<?> node) {
        var branch = branches.remove(node);
        if (branch.file != null) {
            unmatch(branch);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (node.getChildAt(i) instanceof ChangesBrowserNode<?> child) {
                forget(child);
            }
        }
        rows.remove(node);
        previous.remove(node);
    }

    // Keep known counts even in an incomplete folder. Removing the last unknown restores its total.
    private final class Branch extends RowTotal {
        final ChangesBrowserNode<?> node;
        final TreeChange file;
        final boolean unversioned;
        final int created = batch;
        Branch parent;
        LineStats own;
        Set<Branch> duplicates;

        Branch(ChangesBrowserNode<?> node, TreeChange file, boolean unversioned) {
            this.node = node;
            this.file = file;
            this.unversioned = unversioned;
        }

        void attach(Branch child) {
            child.parent = this;
            propagate(child);
        }

        // A duplicate hides a previously unique file. Removing it restores the same contribution.
        void replaceFile(LineStats before, LineStats after, int missing) {
            var delta = new RowTotal();
            delta.adjust(LineStats.difference(after, before), Boolean.compare(after != null, before != null), missing);
            propagate(delta);
        }

        void propagate(RowTotal delta) {
            for (Branch branch = this; branch != null; branch = branch.parent) {
                branch.add(delta);
                branch.display();
            }
        }

        private void display() {
            RowTotal.display(node, counts(), rows, created == batch ? null : previous);
        }
    }
}
