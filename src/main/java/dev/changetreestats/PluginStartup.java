package dev.changetreestats;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;

/** Attaches to trees that are already visible when the plugin starts. */
public final class PluginStartup implements ProjectActivity {
    @Override
    public Object execute(Project project, Continuation<? super Unit> continuation) {
        ApplicationManager.getApplication()
                .invokeLater(
                        () -> project.getService(TreeTracker.class).attachVisibleTrees(), project.getDisposed());
        return Unit.INSTANCE;
    }
}
