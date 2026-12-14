package dev.changetreestats;

import com.intellij.ide.projectView.ProjectView;
import com.intellij.ide.projectView.ProjectViewNode;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeList;
import com.intellij.openapi.vcs.changes.ChangeListListener;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiManager;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.update.MergingUpdateQueue;
import com.intellij.util.ui.update.Update;
import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Compute only requested Project rows; a newer revision or edit supersedes a pending result. */
@Service(Service.Level.PROJECT)
public final class ProjectFileStats implements Disposable, ChangeListListener {
    private static final long IDLE_NANOS = TimeUnit.MINUTES.toNanos(5);

    record Row(Change change, LineStats counts) {}

    // Explicit paths supersede status notifications, but never a mapping change.
    private enum Scope {
        NONE, STATUS, PATHS, ALL;

        boolean coversAllFiles() {
            return this == STATUS || this == ALL;
        }
    }

    private static final class Entry {
        final VirtualFile file;
        final Change change;
        final RevisionPair comparison;
        final long fileStamp;
        final long documentStamp;
        final EmptyProgressIndicator progress = new EmptyProgressIndicator(ModalityState.nonModal());
        RevisionStats result;
        long fileVersion;
        // A VCS refresh can verify a replacement before the IDE asks to decorate this row.
        Change verified;
        boolean retry;
        long lastLookup;
        WeakReference<ProjectViewNode<?>> owner;

        Entry(VirtualFile file, Change change, Entry previous) {
            this.file = file;
            this.change = change;
            this.comparison = RevisionPair.of(change.getBeforeRevision(), change.getAfterRevision());
            fileStamp = file.getModificationStamp();
            documentStamp = documentStamp(file);
            LineStats preview = previous != null && comparison.equals(previous.comparison)
                    ? previous.result.counts() : null;
            result = RevisionStats.pending(preview);
        }

        boolean matchesStamps() {
            return fileStamp == file.getModificationStamp() && documentStamp == documentStamp(file);
        }

        void setVerifiedChange(Change current, long version) {
            verified = current;
            fileVersion = version;
        }

        Row row() {
            return new Row(change, result.counts());
        }

        void cancelPending() {
            if (result.status() == RevisionStats.Status.PENDING) {
                progress.cancel();
            }
        }
    }

    private final Project project;
    private final FileUpdates fileUpdates;
    // Oldest lookup first. Worker results and VCS events do not promote entries.
    private final LinkedHashMap<VirtualFile, Entry> entries = new LinkedHashMap<>();
    private Set<Entry> dirty = new HashSet<>();
    // A first lookup has no entry yet. Other files' successful lookups must not invalidate it.
    private long vcsVersion;
    private long clearedAt;
    private long nextFileVersion;
    private Scope scope = Scope.NONE;
    private final ExecutorService worker =
            AppExecutorUtil.createBoundedApplicationPoolExecutor(
                    "Change Tree Stats file diffs", AppExecutorUtil.getAppExecutorService(), 2, this);
    private final MergingUpdateQueue updates =
            new MergingUpdateQueue("Change Tree Stats project rows", 180, true, null, this);
    private boolean disposed;

    public ProjectFileStats(Project project) {
        this.project = project;
        fileUpdates = project.getService(FileUpdates.class);
        // Observe VCS events even before the first lookup has produced a cache entry.
        project.getMessageBus().connect(this).subscribe(ChangeListListener.TOPIC, this);
    }

    private long versionOf(Entry entry) {
        return entry == null ? vcsVersion : entry.fileVersion;
    }

    Row lookup(ProjectViewNode<?> node, VirtualFile file, Function<VirtualFile, Change> changeFor) {
        Entry previous;
        long version;
        synchronized (this) {
            if (disposed) {
                return null;
            }
            previous = entries.get(file);
            if (previous != null && previous.verified != null
                    && !scope.coversAllFiles() && previous.matchesStamps()) {
                if (previous.change == previous.verified && !previous.retry) {
                    return touch(node, previous);
                }
                return cacheChange(node, file, previous.verified, previous);
            }
            version = versionOf(previous);
        }

        // Query outside the cache lock. A newer lookup or removal takes precedence.
        for (int attempt = 0; ; attempt++) {
            Change change = changeFor.apply(file);
            synchronized (this) {
                if (disposed || (previous == null && version < clearedAt)) {
                    return null;
                }
                Entry current = entries.get(file);
                if (current == previous && versionOf(current) == version) {
                    return cacheChange(node, file, change, current);
                }
                if (current != null || previous != null) {
                    return current == null ? null : current.row();
                }
                // No cached row can receive the update yet. Retry once, then defer to the UI queue.
                if (attempt > 0) {
                    refresh(file);
                    return null;
                }
                version = vcsVersion;
            }
        }
    }

    private Row cacheChange(ProjectViewNode<?> node, VirtualFile file, Change change, Entry entry) {
        if (change == null) {
            if (entry != null) {
                remove(entry);
            }
            return null;
        }
        if (entry == null || entry.retry || entry.change != change || !entry.matchesStamps()) {
            if (entry != null) {
                dirty.remove(entry);
                entry.cancelPending();
            } else if (entries.isEmpty()) {
                fileUpdates.watchProject(this);
            }
            entry = new Entry(file, change, entry);
            schedule(entry);
        }
        entry.setVerifiedChange(change, ++nextFileVersion);
        var row = touch(node, entry);
        evictIdle(entry.lastLookup);
        return row;
    }

    private Row touch(ProjectViewNode<?> node, Entry entry) {
        entry.lastLookup = System.nanoTime();
        if (entry.owner == null || entry.owner.get() != node) {
            entry.owner = new WeakReference<>(node);
        }
        entries.putLast(entry.file, entry);
        return entry.row();
    }

    private static long documentStamp(VirtualFile file) {
        var document = FileDocumentManager.getInstance().getCachedDocument(file);
        return document == null ? -1 : document.getModificationStamp();
    }

    private void schedule(Entry entry) {
        worker.execute(() -> {
            RevisionStats result = null;
            try {
                result = ProgressManager.getInstance().runProcess(() -> RevisionStats.compare(
                        entry.change.getBeforeRevision(), entry.change.getAfterRevision(),
                        entry.progress, entry.result.counts() != null), entry.progress);
            } finally {
                publish(entry, result);
            }
        });
    }

    private synchronized void publish(Entry entry, RevisionStats result) {
        if (entries.get(entry.file) != entry) {
            return;
        }
        LineStats preview = entry.result.counts();
        // Keep the preview on cancellation and retry on the next VCS update.
        entry.result = result == null ? new RevisionStats(preview, RevisionStats.Status.UNAVAILABLE) : result;
        if (entry.result.status() == RevisionStats.Status.UNAVAILABLE) {
            dirty.add(entry);
        }
        if (!Objects.equals(preview, entry.result.counts())) {
            refresh(entry.file);
        }
    }

    synchronized void fileChanged(VirtualFile file) {
        if (invalidate(file)) {
            refresh(file);
        }
    }

    private boolean invalidate(VirtualFile file) {
        var entry = entries.get(file);
        if (entry == null) {
            return false;
        }
        entry.setVerifiedChange(null, ++nextFileVersion);
        dirty.add(entry);
        return true;
    }

    @Override
    public void changesAdded(Collection<? extends Change> changes, ChangeList list) {
        markChanges(changes);
    }

    @Override
    public void changesRemoved(Collection<? extends Change> changes, ChangeList list) {
        markChanges(changes);
    }

    @Override
    public void changesMoved(Collection<? extends Change> changes, ChangeList from, ChangeList to) {
        markChanges(changes);
    }

    private void markChanges(Collection<? extends Change> changes) {
        synchronized (this) {
            if (changes.isEmpty() || entries.isEmpty()) {
                vcsVersion++;
                return;
            }
            markScope(changes.size() >= entries.size() ? Scope.ALL : Scope.PATHS);
            if (scope == Scope.ALL) {
                return;
            }
        }
        for (Change change : changes) {
            var before = change.getBeforeRevision();
            var after = change.getAfterRevision();
            if (after != null) {
                markPath(after.getFile());
            }
            if (before != null && (after == null || !before.getFile().equals(after.getFile()))) {
                markPath(before.getFile());
            }
        }
    }

    private void markPath(FilePath path) {
        var file = path.getVirtualFile();
        synchronized (this) {
            if (file == null) {
                // A deleted or renamed path may no longer resolve to its cached VirtualFile.
                scope = Scope.ALL;
            } else {
                invalidate(file);
            }
        }
    }

    private synchronized void markScope(Scope change) {
        vcsVersion++;
        if (change.compareTo(scope) > 0) {
            scope = change;
        }
    }

    @Override
    public void changedFileStatusChanged() {
        markScope(Scope.STATUS);
    }

    @Override
    public void unchangedFileStatusChanged() {
        markScope(Scope.STATUS);
    }

    @Override
    public void changeListChanged(ChangeList list) {
        markScope(Scope.STATUS);
    }

    @Override
    public void allChangeListsMappingsChanged() {
        markScope(Scope.ALL);
    }

    @Override
    public void changeListRemoved(ChangeList list) {
        markScope(Scope.ALL);
    }

    synchronized void evictIdle(long now) {
        while (!entries.isEmpty()) {
            var entry = entries.firstEntry().getValue();
            if (now - entry.lastLookup < IDLE_NANOS) {
                break;
            }
            // The IDE can keep a visible row without invoking the decorator for minutes.
            if (entry.owner.get() == null) {
                remove(entry);
            } else {
                entry.lastLookup = now;
                entries.putLast(entry.file, entry);
            }
        }
    }

    @Override
    public void changeListUpdateDone() {
        refreshChanges(ChangeListManager.getInstance(project)::getChange);
    }

    void refreshChanges(Function<VirtualFile, Change> changeFor) {
        Set<Entry> pending;
        long version;
        synchronized (this) {
            evictIdle(System.nanoTime());
            if (scope.coversAllFiles()) {
                dirty.addAll(entries.values());
            }
            scope = Scope.NONE;
            if (dirty.isEmpty()) {
                return;
            }
            pending = dirty;
            dirty = new HashSet<>();
            version = ++nextFileVersion;
            pending.forEach(entry -> entry.setVerifiedChange(null, version));
        }

        // Query outside the cache lock. On cancellation only unfinished entries remain.
        try {
            var iterator = pending.iterator();
            while (iterator.hasNext()) {
                Entry entry = iterator.next();
                Change current = entry.file.isValid() ? changeFor.apply(entry.file) : null;
                refreshChange(entry, version, current);
                iterator.remove();
            }
        } finally {
            synchronized (this) {
                for (Entry entry : pending) {
                    if (isCurrent(entry, version)) {
                        dirty.add(entry);
                    }
                }
            }
        }
    }

    private boolean isCurrent(Entry entry, long version) {
        return entry.fileVersion == version && entries.get(entry.file) == entry;
    }

    private synchronized void refreshChange(Entry entry, long version, Change current) {
        if (!isCurrent(entry, version) || dirty.contains(entry)) {
            return;
        }
        if (current == null) {
            remove(entry);
        } else {
            entry.setVerifiedChange(current, ++nextFileVersion);
            entry.retry = entry.result.status() == RevisionStats.Status.UNAVAILABLE;
            if (entry.change == current && !entry.retry) {
                return;
            }
        }
        refresh(entry.file);
    }

    private void remove(Entry entry) {
        entries.remove(entry.file);
        if (entries.isEmpty()) {
            fileUpdates.watchProject(null);
        }
        dirty.remove(entry);
        entry.cancelPending();
    }

    private void refresh(VirtualFile file) {
        updates.queue(Update.create(file, () -> updateRow(file)));
    }

    private void updateRow(VirtualFile file) {
        if (project.isDisposed() || !file.isValid() || !StatsSettings.options().shows(StatsView.PROJECT)) {
            return;
        }
        var pane = ProjectView.getInstance(project).getCurrentProjectViewPane();
        if (pane == null) {
            return;
        }
        var psi = ReadAction.computeBlocking(() -> PsiManager.getInstance(project).findFile(file));
        if (psi != null) {
            pane.updateFrom(psi, false, false);
        }
    }

    static void refreshView(Project project) {
        var stats = project.getServiceIfCreated(ProjectFileStats.class);
        if (stats != null && !StatsSettings.options().shows(StatsView.PROJECT)) {
            stats.clear();
        }
        var view = project.getServiceIfCreated(ProjectView.class);
        if (view != null) {
            view.refresh();
        }
    }

    synchronized void clear() {
        clearedAt = ++vcsVersion;
        fileUpdates.watchProject(null);
        updates.cancelAllUpdates();
        entries.values().forEach(Entry::cancelPending);
        entries.clear();
        dirty.clear();
        scope = Scope.NONE;
    }

    @Override
    public synchronized void dispose() {
        disposed = true;
        clear();
    }
}
