package dev.changetreestats;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.util.containers.ContainerUtil;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentMap;

/** Shares immutable Git comparisons between the two panes of a Push dialog. */
final class PushCache {
    private final ConcurrentMap<RevisionPair, CompletableFuture<RevisionStats>> files =
            ContainerUtil.createConcurrentSoftValueMap();

    boolean isEmpty() {
        return files.isEmpty();
    }

    // The EDT must never wait for an in-flight read or start a comparison.
    RevisionStats preview(TreeChange.Key key) {
        var future = files.get(key);
        return future == null ? null : future.getNow(null);
    }

    RevisionStats compare(Change change, ProgressIndicator progress) {
        var before = change.getBeforeRevision();
        var after = change.getAfterRevision();
        var key = RevisionStats.hasNoText(before) || RevisionStats.hasNoText(after)
                ? null : RevisionPair.of(before, after);
        return key != null && key.immutable() ? compareImmutable(key, before, after, progress)
                : RevisionStats.compare(before, after, progress, true);
    }

    RevisionStats compareImmutable(RevisionPair key, ContentRevision before, ContentRevision after,
            ProgressIndicator progress) {
        while (true) {
            progress.checkCanceled();
            var existing = files.get(key);
            if (existing != null) {
                var value = ProgressIndicatorUtils.awaitWithCheckCanceled(existing, progress);
                if (value != null) {
                    return value;
                }
                // The other pane cancelled its read. This request still needs the file.
                continue;
            }

            var pending = new CompletableFuture<RevisionStats>();
            if (files.putIfAbsent(key, pending) != null) {
                continue;
            }
            var owner = progress instanceof TreeCalculationQueue.ReadProgress read ? read : null;
            if (owner != null) {
                owner.onCancel = () -> {
                    files.remove(key, pending);
                    pending.complete(null);
                };
            }
            RevisionStats result = null;
            try {
                // compare checks cancellation before the first read, including a race with registration.
                result = RevisionStats.compare(before, after, progress, true);
                return result;
            } finally {
                if (owner != null) {
                    owner.onCancel = null;
                }
                if (result == null || result.status() != RevisionStats.Status.READY) {
                    files.remove(key, pending);
                }
                pending.complete(result);
            }
        }
    }
}
