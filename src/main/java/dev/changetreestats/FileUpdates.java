package dev.changetreestats;

import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.util.messages.MessageBusConnection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Share one document and VFS listener between visible trees and cached Project rows. */
@Service(Service.Level.PROJECT)
public final class FileUpdates implements Disposable, DocumentListener, BulkFileListener {
    private final Project project;
    private volatile Consumer<Set<String>> trees;
    private volatile ProjectFileStats rows;
    private MessageBusConnection edits;

    public FileUpdates(Project project) {
        this.project = project;
    }

    synchronized void watchTrees(Consumer<Set<String>> listener) {
        trees = listener;
        updateListeners();
    }

    synchronized void watchProject(ProjectFileStats listener) {
        rows = listener;
        updateListeners();
    }

    private void updateListeners() {
        boolean needed = rows != null || trees != null;
        if (needed && edits == null) {
            edits = project.getMessageBus().connect(this);
            edits.subscribe(VirtualFileManager.VFS_CHANGES, this);
            EditorFactory.getInstance().getEventMulticaster().addDocumentListener(this, edits);
        } else if (!needed && edits != null) {
            edits.disconnect();
            edits = null;
        }
    }

    @Override
    public void documentChanged(DocumentEvent event) {
        if (IntentionPreviewUtils.isIntentionPreviewActive()) {
            return;
        }
        var file = FileDocumentManager.getInstance().getFile(event.getDocument());
        if (file == null) {
            return;
        }
        var stats = rows;
        if (stats != null) {
            stats.fileChanged(file);
        }
        var listener = trees;
        if (listener != null) {
            listener.accept(Set.of(file.getPath()));
        }
    }

    @Override
    public void after(List<? extends VFileEvent> events) {
        var stats = rows;
        var listener = trees;
        Set<String> paths = new HashSet<>();
        for (var event : events) {
            // Project also needs renames and removals. VCS trees handle those through their models.
            if (stats != null) {
                stats.fileChanged(event.getFile());
            }
            if (listener != null && event instanceof VFileContentChangeEvent) {
                paths.add(event.getPath());
            }
        }
        if (listener != null && !paths.isEmpty()) {
            listener.accept(paths);
        }
    }

    @Override
    public synchronized void dispose() {
        // The message bus disposes the connection with this service.
        trees = null;
        rows = null;
        edits = null;
    }
}
