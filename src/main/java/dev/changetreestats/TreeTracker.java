package dev.changetreestats;

import com.intellij.dvcs.push.ui.PushLog;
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
import javax.swing.JTree;
import javax.swing.SwingUtilities;

/** Tracks visible VCS trees and retains previews for hidden tabs. */
@Service(Service.Level.PROJECT)
public final class TreeTracker implements Disposable {
    private final Project project;
    private final Map<ChangesTree, TreeBinding> bindings = new IdentityHashMap<>();
    private final Map<ChangesTree, PushBinding> pushBindings = new IdentityHashMap<>();
    private final Map<ChangesTree, PushCache> pushCaches = new IdentityHashMap<>();
    private final Map<ChangesTree, Map<TreeChange.Key, RevisionStats>> hiddenCounts = new WeakHashMap<>();
    // A hidden tree may still have readers blocked in a content provider.
    private final Map<JTree, TreeCalculationQueue.Readers> readers = new WeakHashMap<>();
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
        // The files browser supplies the project and lifetime even when its own counts are off.
        var push = tree.isShowing() ? (PushLog) SwingUtilities.getAncestorOfClass(PushLog.class, tree) : null;
        var options = StatsSettings.options();
        boolean commits = push != null && options.shows(StatsView.PUSH_COMMITS);
        boolean files = push != null && options.shows(StatsView.PUSH_FILES);
        var cache = commits || files ? pushCaches.computeIfAbsent(tree, unused -> new PushCache()) : null;
        if (cache == null) {
            pushCaches.remove(tree);
        }
        if (commits) {
            pushBindings.computeIfAbsent(tree, unused -> new PushBinding(
                    project, push.getTree(), options, readersFor(push.getTree()), cache));
        } else {
            var binding = pushBindings.remove(tree);
            if (binding != null) {
                binding.close();
            }
        }
        if (!tree.isShowing()) {
            detach(tree);
            return;
        }
        StatsView view = push == null ? StatsView.forTree(tree) : StatsView.PUSH_FILES;
        if (!options.shows(view)) {
            detach(tree);
            hiddenCounts.remove(tree);
            return;
        }
        if (bindings.containsKey(tree)) {
            return;
        }
        var cached = hiddenCounts.getOrDefault(tree, Map.of());
        bindings.put(tree, new TreeBinding(tree, view, cached, readersFor(tree), cache));
        hiddenCounts.remove(tree);
        if (bindings.size() == 1) {
            updates.watchTrees(this::filesChanged);
        }
    }

    private TreeCalculationQueue.Readers readersFor(JTree tree) {
        return readers.computeIfAbsent(tree, unused -> new TreeCalculationQueue.Readers());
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
        pushBindings.values().forEach(PushBinding::updatePresentation);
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
            pushBindings.values().forEach(PushBinding::close);
            pushBindings.clear();
            pushCaches.clear();
            hiddenCounts.clear();
            readers.clear();
        });
    }
}
