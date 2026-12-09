package dev.changetreestats;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.util.ui.UIUtil;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import javax.swing.SwingUtilities;

/** Tracks visible VCS trees in one project. Edit listeners live as long as the last visible tree. */
@Service(Service.Level.PROJECT)
public final class TreeTracker implements Disposable, DocumentListener, BulkFileListener {
    private final Project project;
    private final Map<ChangesTree, TreeBinding> bindings = new IdentityHashMap<>();
    private final Map<ChangesTree, Map<TreeChange.Key, LineStats>> hiddenCounts = new WeakHashMap<>();
    private Disposable editListeners;

    public TreeTracker(Project project) {
        this.project = project;
        var app = ApplicationManager.getApplication();
        app.getService(WindowTrees.class);
        var connection = app.getMessageBus().connect(this);
        connection.subscribe(StatsSettings.Listener.TOPIC, this::settingsChanged);
        connection.subscribe(
                EditorColorsManager.TOPIC,
                scheme -> app.invokeLater(() -> {
                    if (!StatsSettings.options().useCustomColors) {
                        refreshPresentation(StatsSettings.options().shows(StatsView.PROJECT));
                    }
                }, project.getDisposed()));
    }

    private void listenForEdits() {
        editListeners = Disposer.newDisposable("Change Tree Stats document listeners");
        var editorEvents = EditorFactory.getInstance().getEventMulticaster();
        editorEvents.addDocumentListener(this, editListeners);
        project.getMessageBus().connect(editListeners).subscribe(VirtualFileManager.VFS_CHANGES, this);
    }

    @Override
    public void documentChanged(DocumentEvent event) {
        VirtualFile file = FileDocumentManager.getInstance().getFile(event.getDocument());
        if (file != null) {
            filesChanged(Set.of(file.getPath()));
        }
    }

    @Override
    public void after(List<? extends VFileEvent> events) {
        Set<String> paths = new HashSet<>();
        for (var event : events) {
            if (event instanceof VFileContentChangeEvent) {
                paths.add(event.getPath());
            }
        }
        if (!paths.isEmpty()) {
            filesChanged(paths);
        }
    }

    private void detach(ChangesTree tree) {
        TreeBinding binding = bindings.remove(tree);
        if (binding != null) {
            hiddenCounts.put(tree, binding.close());
        }
        if (bindings.isEmpty() && editListeners != null) {
            Disposer.dispose(editListeners);
            editListeners = null;
        }
    }

    void update(ChangesTree tree) {
        if (!tree.isShowing()) {
            detach(tree);
            return;
        }
        StatsView view = StatsView.forTree(tree);
        if (!StatsSettings.options().shows(view)) {
            detach(tree);
            hiddenCounts.remove(tree);
            return;
        }
        bindings.computeIfAbsent(tree, showingTree ->
                new TreeBinding(showingTree, view, hiddenCounts.getOrDefault(showingTree, Map.of())));
        hiddenCounts.remove(tree);
        if (editListeners == null) {
            listenForEdits();
        }
    }

    void attachVisibleTrees() {
        WindowTrees.forEachShowing(project, this::update);
    }

    private void settingsChanged(boolean projectRowsChanged) {
        attachVisibleTrees();
        refreshPresentation(projectRowsChanged);
    }

    private void refreshPresentation(boolean projectRowsChanged) {
        bindings.values().forEach(TreeBinding::updatePresentation);
        if (projectRowsChanged) {
            ProjectFileStats.refreshView(project);
        }
    }

    private void filesChanged(Set<String> paths) {
        if (!SwingUtilities.isEventDispatchThread()) {
            ApplicationManager.getApplication().invokeLater(() -> filesChanged(paths), project.getDisposed());
            return;
        }
        for (TreeBinding binding : bindings.values()) {
            binding.filesChanged(paths);
        }
    }

    @Override
    public void dispose() {
        UIUtil.invokeAndWaitIfNeeded(() -> {
            List.copyOf(bindings.keySet()).forEach(this::detach);
            hiddenCounts.clear();
        });
    }
}
