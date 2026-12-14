package dev.changetreestats;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.util.ui.UIUtil;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import javax.swing.SwingUtilities;

/** Tracks visible VCS trees and retains previews for hidden tabs. */
@Service(Service.Level.PROJECT)
public final class TreeTracker implements Disposable {
    private final Project project;
    private final Map<ChangesTree, TreeBinding> bindings = new IdentityHashMap<>();
    private final Map<ChangesTree, Map<TreeChange.Key, RevisionStats>> hiddenCounts = new WeakHashMap<>();
    // A hidden tree may still have readers blocked in a content provider.
    private final Map<ChangesTree, TreeCalculationQueue.Readers> readers = new WeakHashMap<>();
    private final FileUpdates updates;

    public TreeTracker(Project project) {
        this.project = project;
        updates = project.getService(FileUpdates.class);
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

    private void detach(ChangesTree tree) {
        TreeBinding binding = bindings.remove(tree);
        if (binding != null) {
            hiddenCounts.put(tree, binding.close());
            if (bindings.isEmpty()) {
                updates.watchTrees(null);
            }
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
        if (bindings.containsKey(tree)) {
            return;
        }
        var cached = hiddenCounts.getOrDefault(tree, Map.of());
        var slots = readers.computeIfAbsent(tree, unused -> new TreeCalculationQueue.Readers());
        bindings.put(tree, new TreeBinding(tree, view, cached, slots));
        hiddenCounts.remove(tree);
        if (bindings.size() == 1) {
            updates.watchTrees(this::filesChanged);
        }
    }

    void attachVisibleTrees() {
        WindowTrees.forEachShowing(project, this::update);
    }

    private void settingsChanged(boolean treeViewsChanged, boolean projectRowsChanged) {
        if (treeViewsChanged) {
            attachVisibleTrees();
        }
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
        for (var binding : bindings.values()) {
            binding.filesChanged(paths);
        }
    }

    @Override
    public void dispose() {
        UIUtil.invokeAndWaitIfNeeded(() -> {
            List.copyOf(bindings.keySet()).forEach(this::detach);
            hiddenCounts.clear();
            readers.clear();
        });
    }
}
