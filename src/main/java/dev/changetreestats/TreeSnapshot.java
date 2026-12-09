package dev.changetreestats;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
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
    private record Entry(ChangesBrowserNode<?> node, int parent, boolean leaf, TreeChange file) {}

    private final Project project;
    private final Map<TreeChange.Key, Integer> occurrences = new HashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final Set<String> localPaths = new HashSet<>();

    TreeSnapshot(Project project, ChangesBrowserNode<?> root, StatsView view) {
        this.project = project;
        capture(root, -1, false, MergeRequestSupport.forView(view));
    }

    boolean includes(String path) {
        return localPaths.contains(path);
    }

    private void capture(
            ChangesBrowserNode<?> node, int parentIndex, boolean insideUnversionedGroup, MergeRequestSupport review) {
        Object value = node.getUserObject();
        boolean unversioned = insideUnversionedGroup || value == ChangesBrowserNode.UNVERSIONED_FILES_TAG;
        boolean leaf = node.isLeaf();
        TreeChange file = TreeChange.from(value, project, unversioned && leaf, review);
        if (file != null) {
            occurrences.merge(file.key(), 1, Integer::sum);
            rememberLocalPath(file.before());
            rememberLocalPath(file.after());
        }
        int index = entries.size();
        entries.add(new Entry(node, parentIndex, leaf, file));
        for (int i = 0; i < node.getChildCount(); i++) {
            if (node.getChildAt(i) instanceof ChangesBrowserNode<?> child) {
                capture(child, index, unversioned, review);
            }
        }
    }

    private void rememberLocalPath(ContentRevision revision) {
        if (revision instanceof CurrentContentRevision) {
            localPaths.add(revision.getFile().getPath());
        }
    }

    record Counts(Map<ChangesBrowserNode<?>, LineStats> rows, Map<TreeChange.Key, LineStats> files) {}

    boolean hasFiles() {
        return !occurrences.isEmpty();
    }

    Counts calculate(
            ProgressIndicator progress, Map<ChangesBrowserNode<?>, LineStats> previous, Set<String> changedPaths) {
        var shelves = new ShelfPatches(project, progress);
        Map<TreeChange.Key, LineStats> files = new HashMap<>();
        Map<ChangesBrowserNode<?>, LineStats> rows = new IdentityHashMap<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            progress.checkCanceled();
            Entry entry = entries.get(i);
            TreeChange file = entry.file();
            LineStats own = null;
            if (file != null) {
                own = previous != null && entry.leaf() && !file.affectedBy(changedPaths)
                        ? previous.get(entry.node()) : file.count(shelves);
                if (occurrences.get(file.key()) == 1) {
                    files.put(file.key(), own);
                }
            }
            addRow(rows, entry, own);
        }
        return new Counts(Collections.unmodifiableMap(rows), Collections.unmodifiableMap(files));
    }

    Map<ChangesBrowserNode<?>, LineStats> restore(Map<TreeChange.Key, LineStats> files) {
        Map<ChangesBrowserNode<?>, LineStats> rows = new IdentityHashMap<>();
        boolean[] incomplete = new boolean[entries.size()];
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            TreeChange file = entry.file();
            // The same path and revision can occur in multiple rows with different counts.
            boolean unknown = file != null && (occurrences.get(file.key()) != 1 || !files.containsKey(file.key()));
            if (incomplete[i] || unknown) {
                rows.remove(entry.node());
                if (entry.parent() >= 0) {
                    incomplete[entry.parent()] = true;
                }
                continue;
            }
            addRow(rows, entry, file == null ? null : files.get(file.key()));
        }
        return Collections.unmodifiableMap(rows);
    }

    // Children have already contributed their totals by the time the reverse walk reaches a parent.
    private void addRow(Map<ChangesBrowserNode<?>, LineStats> rows, Entry entry, LineStats own) {
        if (own != null) {
            rows.merge(entry.node(), own, LineStats::plus);
        }
        LineStats subtotal = rows.get(entry.node());
        if (entry.parent() >= 0 && subtotal != null) {
            rows.merge(entries.get(entry.parent()).node(), subtotal, LineStats::plus);
        }
    }
}
