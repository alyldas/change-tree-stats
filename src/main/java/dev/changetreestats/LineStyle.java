package dev.changetreestats;

import com.intellij.openapi.editor.colors.ColorKey;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsUtil;
import com.intellij.ui.SimpleTextAttributes;
import java.awt.Color;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

record LineStyle(
        boolean showFolderTotals,
        boolean showZeroCounts,
        SimpleTextAttributes added,
        SimpleTextAttributes deleted) {
    static LineStyle from(StatsSettings.Options options, LineStyle previous) {
        return resolve(options, EditorColorsUtil::getGlobalOrDefaultColor, previous);
    }

    static LineStyle resolve(StatsSettings.Options options, Function<ColorKey, Color> theme, LineStyle previous) {
        Color added = options.useCustomColors
                ? new Color(options.addedRgb) : theme.apply(EditorColors.ADDED_LINES_COLOR);
        Color deleted = options.useCustomColors
                ? new Color(options.deletedRgb) : theme.apply(EditorColors.DELETED_LINES_COLOR);
        if (previous != null
                && previous.showFolderTotals == options.showFolderTotals
                && previous.showZeroCounts == options.showZeroCounts
                && Objects.equals(previous.added.getFgColor(), added)
                && Objects.equals(previous.deleted.getFgColor(), deleted)) {
            return previous;
        }
        return new LineStyle(options.showFolderTotals, options.showZeroCounts, plain(added), plain(deleted));
    }

    boolean visible(LineStats stats, boolean leaf) {
        return stats != null && (leaf || showFolderTotals)
                && (showZeroCounts || stats.added() > 0 || stats.deleted() > 0);
    }

    void append(LineStats stats, BiConsumer<String, SimpleTextAttributes> append) {
        boolean showAdded = showZeroCounts || stats.added() > 0;
        if (showAdded) {
            append.accept(stats.added() == 0 ? "  +0" : "  +" + stats.added(), added);
        }
        if (showZeroCounts || stats.deleted() > 0) {
            String prefix = showAdded ? " −" : "  −";
            append.accept(stats.deleted() == 0 ? " −0" : prefix + stats.deleted(), deleted);
        }
    }

    private static SimpleTextAttributes plain(Color color) {
        return new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, color);
    }
}
