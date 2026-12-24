package dev.changetreestats;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Captures Swing nodes on the EDT. Background calculations use them only as map keys. */
final class TreeSnapshot {
    interface FileResolver {
        TreeChange resolve(ChangesBrowserNode<?> node, boolean unversioned);
    }

    private record Entry(
            ChangesBrowserNode<?> node, int index, int parent, TreeChange file, Object value, int children) {
        boolean matchesFileRevisions() {
            return file != null && children == 0 && value instanceof Change change
                    && change.getBeforeRevision() == file.before() && change.getAfterRevision() == file.after();
        }
    }

    private final Project project;
    private final StatsView view;
    private final List<Entry> entries;
    private int fileCount;
    private final Map<String, List<Integer>> localRows = new HashMap<>();
    // Publish a complete index before the first potentially slow revision read.
    private volatile Map<ChangesBrowserNode<?>, Entry> byNode;

    TreeSnapshot(Project project, ChangesBrowserNode<?> root, StatsView view) {
        this(project, root, view, root.getChildCount() + 1, resolver(project, view));
    }

    TreeSnapshot(Project project, ChangesBrowserNode<?> root, StatsView view, int size,
            FileResolver resolver) {
        this.project = project;
        this.view = view;
        entries = new ArrayList<>(size);
        capture(root, -1, false, resolver);
    }

    private static FileResolver resolver(Project project, StatsView view) {
        var review = MergeRequestSupport.forView(view);
        return (node, unversioned) -> TreeChange.from(node.getUserObject(), project, unversioned, review);
    }

    List<Integer> rowsFor(String path) {
        return localRows.getOrDefault(path, List.of());
    }

    // A recount can keep the current preview. Replaced nodes need new labels before Swing measures them.
    record RowUpdate(boolean rebuildPreview, Set<String> paths) {
        static final RowUpdate REBUILD = new RowUpdate(true, null);
        static final RowUpdate RECOUNT = new RowUpdate(false, null);
        static final RowUpdate LABELS = new RowUpdate(false, Set.of());

        boolean needsSnapshot() {
            return paths == null;
        }
    }

    // Only the worker needs the frequencies. The UI retains the node index and the unique results.
    private Map<TreeChange.Key, Integer> indexNodes(ProgressIndicator progress) {
        var index = new IdentityHashMap<ChangesBrowserNode<?>, Entry>(entries.size());
        var occurrences = HashMap.<TreeChange.Key, Integer>newHashMap(fileCount);
        for (var entry : entries) {
            progress.checkCanceled();
            index.put(entry.node(), entry);
            if (entry.file() != null) {
                occurrences.merge(entry.file().key(), 1, Integer::sum);
            }
        }
        byNode = index;
        return occurrences;
    }

    boolean indexed() {
        return byNode != null;
    }

    RowUpdate checkRows(ChangesBrowserNode<?> root, Object[] children, Counts counts) {
        if (entries.getFirst().node() != root) {
            return RowUpdate.REBUILD;
        }
        if (children == null || children.length == 0) {
            for (var entry : entries) {
                if (!unchanged(entry)) {
                    return RowUpdate.REBUILD;
                }
            }
            return RowUpdate.RECOUNT;
        }

        var index = byNode;
        if (index == null) {
            return RowUpdate.REBUILD;
        }
        boolean recount = view == StatsView.STAGING;
        Set<String> paths = null;
        for (Object child : children) {
            var entry = index.get(child);
            if (entry == null || !unchanged(entry)) {
                return RowUpdate.REBUILD;
            }
            // Even after deciding to recount, a later node may invalidate the preview.
            if (recount || !entry.matchesFileRevisions()) {
                recount = true;
                continue;
            }
            var file = entry.file();
            if (counts == null ? immutablePair(file) != null : counts.reusable.get(entry.index())) {
                continue;
            }
            if (!(file.before() instanceof CurrentContentRevision || file.after() instanceof CurrentContentRevision)) {
                recount = true;
                continue;
            }
            if (paths == null) {
                paths = HashSet.newHashSet(2);
            }
            if (file.before() instanceof CurrentContentRevision before) {
                paths.add(before.getFile().getPath());
            }
            if (file.after() instanceof CurrentContentRevision after) {
                paths.add(after.getFile().getPath());
            }
        }
        if (recount || (paths != null && !localRows.keySet().containsAll(paths))) {
            return RowUpdate.RECOUNT;
        }
        return paths == null ? RowUpdate.LABELS : new RowUpdate(false, paths);
    }

    private RevisionPair immutablePair(TreeChange file) {
        return view != StatsView.STAGING && file.key() instanceof RevisionPair pair && pair.immutable() ? pair : null;
    }

    private boolean unchanged(Entry entry) {
        var node = entry.node();
        return node.getUserObject() == entry.value() && node.getChildCount() == entry.children()
                && (entry.parent() < 0 || node.getParent() == entries.get(entry.parent()).node());
    }

    private void capture(
            ChangesBrowserNode<?> node, int parentIndex, boolean insideUnversionedGroup,
            FileResolver resolver) {
        Object value = node.getUserObject();
        boolean unversioned = insideUnversionedGroup || value == ChangesBrowserNode.UNVERSIONED_FILES_TAG;
        TreeChange file = resolver.resolve(node, unversioned && node.isLeaf());
        int index = entries.size();
        if (file != null) {
            fileCount++;
            rememberLocalPath(file.before(), index);
            rememberLocalPath(file.after(), index);
        }
        int children = node.getChildCount();
        entries.add(new Entry(node, index, parentIndex, file, value, children));
        for (int i = 0; i < children; i++) {
            if (node.getChildAt(i) instanceof ChangesBrowserNode<?> child) {
                capture(child, index, unversioned, resolver);
            }
        }
    }

    private void rememberLocalPath(ContentRevision revision, int index) {
        if (!(revision instanceof CurrentContentRevision)) {
            return;
        }
        // Only allocate a mutable list when the same path occurs on a second row.
        localRows.merge(revision.getFile().getPath(), List.of(index), (rows, next) -> {
            if (rows.getLast().equals(next.getFirst())) {
                return rows;
            }
            var result = rows.size() == 1 ? new ArrayList<>(rows) : rows;
            result.add(next.getFirst());
            return result;
        });
    }

    // A worker builds the initial counts. Only the EDT can apply edits after publication.
    static final class Counts {
        private final Map<ChangesBrowserNode<?>, LineStats> rows;
        private final Map<TreeChange.Key, RevisionStats> files;
        // Decide on the worker so label notifications need no revision hashing on the EDT.
        private final BitSet reusable;
        private final RevisionStats[] own;
        private final RowTotal[] totals;

        private Counts(int size, int fileCount) {
            rows = new IdentityHashMap<>(size);
            files = HashMap.newHashMap(fileCount);
            reusable = new BitSet(size);
            own = new RevisionStats[size];
            totals = new RowTotal[size];
        }

        private void addRow(Entry entry, LineStats fileCounts, boolean missing) {
            // Children come first. Only parents need an accumulator.
            var total = totals[entry.index()];
            if (total != null) {
                total.addFile(fileCounts, missing);
            }
            RowTotal.display(entry.node(), total == null ? fileCounts : total.counts(), rows, null);
            int parent = entry.parent();
            if (parent < 0) {
                return;
            }
            if (totals[parent] == null) {
                totals[parent] = new RowTotal();
            }
            if (total == null) {
                totals[parent].addFile(fileCounts, missing);
            } else {
                totals[parent].add(total);
            }
        }

        Map<ChangesBrowserNode<?>, LineStats> rows() {
            return rows;
        }

        Map<TreeChange.Key, RevisionStats> files() {
            return files;
        }
    }

    boolean hasFiles() {
        return fileCount != 0;
    }

    Counts calculate(ProgressIndicator progress, Map<TreeChange.Key, RevisionStats> previous) {
        return calculate(progress, previous, null);
    }

    Counts calculate(ProgressIndicator progress, Map<TreeChange.Key, RevisionStats> previous, PushCache pushCache) {
        var occurrences = indexNodes(progress);
        var shelves = new ShelfPatches(project, progress);
        var counts = new Counts(entries.size(), occurrences.size());
        for (int i = entries.size() - 1; i >= 0; i--) {
            progress.checkCanceled();
            Entry entry = entries.get(i);
            var file = entry.file();
            if (file == null) {
                counts.addRow(entry, null, false);
                continue;
            }
            boolean unique = occurrences.get(file.key()) == 1;
            var pair = unique ? immutablePair(file) : null;
            var cached = unique ? previous.get(file.key()) : null;
            RevisionStats result;
            if (pair != null && cached != null && cached.status() == RevisionStats.Status.READY) {
                result = cached;
            } else if (pair != null && pushCache != null) {
                result = pushCache.compareImmutable(pair, file.before(), file.after(), progress);
            } else {
                boolean retry = view == StatsView.PUSH_FILES || (cached != null && cached.counts() != null);
                result = file.count(shelves, progress, retry);
            }
            if (pair != null && result.status() == RevisionStats.Status.READY) {
                counts.reusable.set(i);
            }
            if (unique) {
                counts.files.put(file.key(), result);
            }
            counts.own[i] = result;
            counts.addRow(entry, result.counts(), result.awaitingCounts(view));
        }
        return counts;
    }

    RevisionStats recount(ProgressIndicator progress, int index) {
        var file = entries.get(index).file();
        return RevisionStats.compare(file.before(), file.after(), progress, true);
    }

    void keepPending(Counts counts, Set<Integer> indices, Map<TreeChange.Key, RevisionStats> previous) {
        for (int index : indices) {
            var file = entries.get(index).file();
            var cached = counts.files.containsKey(file.key()) ? previous.get(file.key()) : null;
            // Before the first paint no row widths need invalidating.
            applyRow(counts, index, RevisionStats.pending(cached == null ? null : cached.counts()), null);
        }
    }

    Map<ChangesBrowserNode<?>, LineStats> apply(Counts counts, Map<Integer, RevisionStats> changes) {
        var oldRows = new IdentityHashMap<ChangesBrowserNode<?>, LineStats>();
        changes.forEach((index, next) -> applyRow(counts, index, next, oldRows));
        return oldRows;
    }

    private void applyRow(Counts counts, int index, RevisionStats next, Map<ChangesBrowserNode<?>, LineStats> oldRows) {
        var file = entries.get(index).file();
        var previous = counts.own[index];
        var before = previous.counts();
        counts.own[index] = next;
        // The full pass indexed only unique comparisons. Never cache an ambiguous row.
        counts.files.replace(file.key(), next);
        var after = next.counts();
        int missing = Boolean.compare(next.awaitingCounts(view), previous.awaitingCounts(view));
        if (missing == 0 && Objects.equals(before, after)) {
            return;
        }
        int contributors = Boolean.compare(after != null, before != null);
        var delta = LineStats.difference(after, before);
        for (int i = index; i >= 0; i = entries.get(i).parent()) {
            var total = counts.totals[i];
            if (total != null) {
                total.adjust(delta, contributors, missing);
            }
            RowTotal.display(entries.get(i).node(), total == null ? after : total.counts(), counts.rows, oldRows);
        }
    }
}
