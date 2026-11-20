package dev.changetreestats;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.util.ui.UIUtil;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.HierarchyEvent;
import java.util.function.Consumer;
import javax.swing.CellRendererPane;

/** A single visibility listener covers tool windows, dialogs and editor tabs. */
@Service
public final class WindowTrees implements Disposable {
    public WindowTrees() {
        UIUtil.addAwtListener(WindowTrees::visibilityChanged, AWTEvent.HIERARCHY_EVENT_MASK, this);
    }

    private static void visibilityChanged(AWTEvent event) {
        if (!(event instanceof HierarchyEvent change)
                || (change.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0
                || !(change.getSource() instanceof ChangesTree tree)) {
            return;
        }

        Project project = tree.getProject();
        if (project == null || project.isDisposed()) {
            return;
        }
        TreeTracker tracker = project.getServiceIfCreated(TreeTracker.class);
        if (tracker != null) {
            tracker.update(tree);
        }
    }

    static void forEachShowing(Project project, Consumer<ChangesTree> action) {
        for (Window window : Window.getWindows()) {
            visit(window, project, action);
        }
    }

    private static void visit(Component component, Project project, Consumer<ChangesTree> action) {
        if (!component.isShowing() || component instanceof CellRendererPane) {
            return;
        }
        if (component instanceof ChangesTree tree) {
            if (tree.getProject() == project) {
                action.accept(tree);
            }
        } else if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                visit(child, project, action);
            }
        }
    }

    @Override
    public void dispose() {}
}
