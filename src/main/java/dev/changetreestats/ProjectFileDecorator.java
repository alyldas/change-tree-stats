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
    private volatile LineStyle lastStyle;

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
        var row = project.getService(ProjectFileStats.class).lookup(
                node, file, target -> ChangeListManager.getInstance(project).getChange(target));
        if (row == null || row.counts() == null) {
            return;
        }

        var previous = lastStyle;
        var style = LineStyle.from(options, previous);
        if (style != previous) {
            lastStyle = style;
        }
        appendCounts(data, file.getPresentableName(), row.change().getFileStatus().getColor(), row.counts(), style);
    }

    static void appendCounts(
            PresentationData data,
            String fileName,
            Color statusColor,
            LineStats stats,
            LineStyle style) {
        if (!style.visible(stats, true)) {
            return;
        }
        // Adding the first colored fragment replaces the IDE’s plain filename. Keep it as the prefix.
        if (data.getColoredText().isEmpty()) {
            var text = data.getPresentableText();
            var color = data.getForcedTextForeground();
            data.addText(
                    text == null ? fileName : text,
                    new SimpleTextAttributes(
                            SimpleTextAttributes.STYLE_PLAIN, color == null ? statusColor : color));
        }
        style.append(stats, data::addText);
    }
}
