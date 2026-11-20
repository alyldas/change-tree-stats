package dev.changetreestats;

import com.intellij.openapi.editor.colors.ColorKey;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsUtil;
import com.intellij.ui.SimpleTextAttributes;
import java.awt.Color;
import java.util.function.Function;

record LineColors(SimpleTextAttributes added, SimpleTextAttributes deleted) {
    static LineColors from(StatsSettings.Options options) {
        return resolve(options, EditorColorsUtil::getGlobalOrDefaultColor);
    }

    static LineColors resolve(StatsSettings.Options options, Function<ColorKey, Color> theme) {
        if (options.useCustomColors) {
            return new LineColors(plain(new Color(options.addedRgb)), plain(new Color(options.deletedRgb)));
        }
        return new LineColors(
                plain(theme.apply(EditorColors.ADDED_LINES_COLOR)),
                plain(theme.apply(EditorColors.DELETED_LINES_COLOR)));
    }

    private static SimpleTextAttributes plain(Color color) {
        return new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, color);
    }
}
