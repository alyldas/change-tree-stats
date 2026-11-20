package dev.changetreestats;

import com.intellij.ide.projectView.PresentationData;
import com.intellij.ide.projectView.ProjectViewNode;
import com.intellij.ide.projectView.ProjectViewNodeDecorator;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.ui.SimpleTextAttributes;
import java.awt.Color;

/** Adds counts to changed file rows. Package members and folder nodes share this extension point. */
public final class ProjectFileDecorator implements ProjectViewNodeDecorator {
    @Override
    public void decorate(ProjectViewNode<?> node, PresentationData data) {
        var options = StatsSettings.options();
        if (!options.shows(StatsView.PROJECT)) {
            return;
        }
        if (node.getValue() instanceof PsiElement element && !(element instanceof PsiFile)) {
            return;
        }
        var project = node.getProject();
        var file = node.getVirtualFile();
        if (project == null
                || project.isDisposed()
                || file == null
                || file.isDirectory()
                || !file.isValid()) {
            return;
        }
        var change = ChangeListManager.getInstance(project).getChange(file);
        if (change == null) {
            return;
        }
        var stats = project.getService(ProjectFileStats.class).lookup(file, change);
        if (stats == null || (!options.showZeroCounts && stats.added() == 0 && stats.deleted() == 0)) {
            return;
        }

        appendCounts(
                data,
                file.getPresentableName(),
                change.getFileStatus().getColor(),
                stats,
                LineColors.from(options),
                options.showZeroCounts);
    }

    static void appendCounts(
            PresentationData data,
            String fileName,
            Color statusColor,
            LineStats stats,
            LineColors colors,
            boolean zeros) {
        // Adding the first colored fragment replaces the IDE’s plain filename. Keep it as the prefix.
        if (data.getColoredText().isEmpty()) {
            var text = data.getPresentableText();
            var color = data.getForcedTextForeground();
            data.addText(
                    text == null ? fileName : text,
                    new SimpleTextAttributes(
                            SimpleTextAttributes.STYLE_PLAIN, color == null ? statusColor : color));
        }
        stats.appendTo(data::addText, colors, zeros);
    }
}
