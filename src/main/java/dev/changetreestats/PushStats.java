package dev.changetreestats;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.committed.CommittedChangesTreeBrowser;
import com.intellij.vcs.log.VcsFullCommitDetails;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** One outgoing history, newest first as in the Push tree. */
record PushStats(Map<VcsFullCommitDetails, LineStats> commits, LineStats total, boolean unavailable) {
    static PushStats calculate(List<VcsFullCommitDetails> history, boolean includeTotal,
            PushCache cache, ProgressIndicator progress) {
        var rows = HashMap.<VcsFullCommitDetails, LineStats>newHashMap(history.size());
        // Only a combined diff can reuse changes already counted for individual commits.
        boolean combine = includeTotal && history.size() > 1;
        var files = combine ? new IdentityHashMap<Change, RevisionStats>() : null;
        var changes = combine ? new ArrayList<Change>() : null;
        boolean unavailable = false;
        for (var commit : history.reversed()) {
            progress.checkCanceled();
            var commitChanges = commit.getChanges();
            var sum = count(commitChanges, files, cache, progress);
            unavailable |= sum.incomplete();
            if (sum.counts() != null) {
                rows.put(commit, sum.counts());
            }
            if (combine) {
                changes.addAll(commitChanges);
            }
        }

        // Match PushLog: compose changes oldest first so edits undone later disappear.
        LineStats total = null;
        if (includeTotal && history.size() == 1) {
            total = rows.get(history.getFirst());
        } else if (combine && !changes.isEmpty()) {
            progress.checkCanceled();
            var combined = CommittedChangesTreeBrowser.zipChanges(changes);
            var sum = count(combined, files, cache, progress);
            unavailable |= sum.incomplete();
            total = combined.isEmpty() ? new LineStats(0, 0) : sum.counts();
        }
        return new PushStats(rows, total, unavailable);
    }

    private static RowTotal count(Collection<Change> changes, Map<Change, RevisionStats> files,
            PushCache cache, ProgressIndicator progress) {
        var sum = new RowTotal();
        for (var change : changes) {
            progress.checkCanceled();
            var result = files == null ? cache.compare(change, progress)
                    : files.computeIfAbsent(change, file -> cache.compare(file, progress));
            sum.addFile(result.counts(), result.awaitingCounts(StatsView.PUSH_COMMITS));
        }
        return sum;
    }
}
