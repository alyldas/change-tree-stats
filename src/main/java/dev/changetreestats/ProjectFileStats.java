package dev.changetreestats;

import com.intellij.ide.projectView.ProjectView;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListListener;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.psi.PsiManager;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.update.MergingUpdateQueue;
import com.intellij.util.ui.update.Update;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;

/** Compute only requested Project rows; a newer revision or edit supersedes a pending result. */
@Service(Service.Level.PROJECT)
public final class ProjectFileStats
        implements Disposable, DocumentListener, BulkFileListener, ChangeListListener {
    private static final class Entry {
        final Change change;
        final RevisionPair comparison;
        final long fileStamp;
        final long documentStamp;
        final EmptyProgressIndicator progress = new EmptyProgressIndicator(ModalityState.nonModal());
        LineStats result;

        Entry(Change change, long fileStamp, long documentStamp) {
            this.change = change;
            this.comparison = RevisionPair.of(change.getBeforeRevision(), change.getAfterRevision());
            this.fileStamp = fileStamp;
            this.documentStamp = documentStamp;
        }
    }

    private final Project project;
    private final Map<VirtualFile, Entry> entries = new HashMap<>();
    private final ExecutorService worker =
            AppExecutorUtil.createBoundedApplicationPoolExecutor(
                    "Change Tree Stats file diffs", AppExecutorUtil.getAppExecutorService(), 2, this);
    private final MergingUpdateQueue updates =
            new MergingUpdateQueue("Change Tree Stats project rows", 180, true, null, this);
    private boolean disposed;

    public ProjectFileStats(Project project) {
        this.project = project;
        var editorEvents = EditorFactory.getInstance().getEventMulticaster();
        editorEvents.addDocumentListener(this, this);

        var bus = project.getMessageBus().connect(this);
        bus.subscribe(VirtualFileManager.VFS_CHANGES, this);
        bus.subscribe(ChangeListListener.TOPIC, this);
    }

    @Override
    public void documentChanged(DocumentEvent event) {
        fileChanged(FileDocumentManager.getInstance().getFile(event.getDocument()));
    }

    @Override
    public void after(List<? extends VFileEvent> events) {
        for (var event : events) {
            fileChanged(event.getFile());
        }
    }

    synchronized LineStats lookup(VirtualFile file, Change change) {
        if (disposed) {
            return null;
        }
        var document = FileDocumentManager.getInstance().getCachedDocument(file);
        long documentStamp = document == null ? -1 : document.getModificationStamp();
        long fileStamp = file.getModificationStamp();
        Entry existing = entries.get(file);
        if (existing != null
                && existing.change == change
                && existing.fileStamp == fileStamp
                && existing.documentStamp == documentStamp) {
            return existing.result;
        }
        if (existing != null) {
            existing.progress.cancel();
        }
        Entry entry = new Entry(change, fileStamp, documentStamp);
        if (existing != null && entry.comparison.equals(existing.comparison)) {
            entry.result = existing.result;
        }
        entries.put(file, entry);
        worker.execute(
                () -> ProgressManager.getInstance().runProcess(() -> calculate(file, entry), entry.progress));
        return entry.result;
    }

    private void calculate(VirtualFile file, Entry entry) {
        entry.progress.checkCanceled();
        LineStats result =
                RevisionStats.compare(entry.change.getBeforeRevision(), entry.change.getAfterRevision());
        synchronized (this) {
            // A newer request may have replaced this entry while the diff was running.
            if (entries.get(file) != entry || Objects.equals(entry.result, result)) {
                return;
            }
            entry.result = result;
        }
        refresh(file);
    }

    private synchronized void fileChanged(VirtualFile file) {
        if (entries.containsKey(file)) {
            refresh(file);
        }
    }

    @Override
    public void changeListUpdateDone() {
        Map<VirtualFile, Entry> snapshot;
        synchronized (this) {
            snapshot = Map.copyOf(entries);
        }
        var manager = ChangeListManager.getInstance(project);
        for (var cached : snapshot.entrySet()) {
            VirtualFile file = cached.getKey();
            Entry entry = cached.getValue();
            Change current = file.isValid() ? manager.getChange(file) : null;
            if (current == entry.change) {
                continue;
            }
            if (current == null) {
                synchronized (this) {
                    if (!entries.remove(file, entry)) {
                        continue;
                    }
                    entry.progress.cancel();
                }
            }
            refresh(file);
        }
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

    private synchronized void clear() {
        updates.cancelAllUpdates();
        entries.values().forEach(entry -> entry.progress.cancel());
        entries.clear();
    }

    @Override
    public synchronized void dispose() {
        disposed = true;
        clear();
    }
}
