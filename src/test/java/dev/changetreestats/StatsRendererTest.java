package dev.changetreestats;

import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode;
import com.intellij.ui.SimpleColoredComponent;
import java.awt.Color;
import java.util.Map;
import java.util.stream.Stream;
import javax.swing.JCheckBox;
import javax.swing.JPanel;
import javax.swing.JTree;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class StatsRendererTest {
    static Stream<Arguments> palettes() {
        return Stream.of(
                arguments("цвета темы", false, Color.CYAN, Color.MAGENTA),
                arguments("пользовательские цвета", true, Color.BLUE, Color.ORANGE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("palettes")
    void rendersBothConfiguredColors(
            String name, boolean custom, Color expectedAdded, Color expectedDeleted) {
        var options = new StatsSettings.Options();
        options.useCustomColors = custom;
        options.addedRgb = Color.BLUE.getRGB();
        options.deletedRgb = Color.ORANGE.getRGB();
        var scheme =
                Map.of(
                        EditorColors.ADDED_LINES_COLOR,
                        Color.CYAN,
                        EditorColors.DELETED_LINES_COLOR,
                        Color.MAGENTA);
        var colors = LineColors.resolve(options, scheme::get);
        var node = ChangesBrowserNode.createRoot();
        var label = new SimpleColoredComponent();
        var renderer =
                new StatsRenderer(
                        (t, n, s, e, l, r, f) -> label,
                        Map.of(node, new LineStats(2, 4)),
                        true,
                        false,
                        colors);

        renderer.getTreeCellRendererComponent(new JTree(), node, false, false, true, 0, false);
        var fragment = label.iterator();
        fragment.next();
        assertEquals(expectedAdded, fragment.getTextAttributes().getFgColor());
        fragment.next();
        assertEquals(expectedDeleted, fragment.getTextAttributes().getFgColor());
    }

    static Stream<Arguments> displayOptions() {
        return Stream.of(
                arguments("папка с итогом", false, true, true, "folder  +0 −4"),
                arguments("папка без итога", false, false, true, "folder"),
                arguments("файл без нулей", true, false, false, "folder  −4"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("displayOptions")
    void preservesNativeCellAndAppendsSelectedCounts(
            String name, boolean leaf, boolean folders, boolean zeros, String expected) {
        var node = ChangesBrowserNode.createRoot();
        var label = new SimpleColoredComponent();
        var cell = new JPanel();
        cell.add(new JCheckBox());
        cell.add(label);
        var renderer =
                new StatsRenderer(
                        (tree, value, selected, expanded, isLeaf, row, focus) -> {
                            label.clear();
                            label.append("folder");
                            return cell;
                        },
                        Map.of(node, new LineStats(0, 4)),
                        folders,
                        zeros,
                        LineColors.resolve(new StatsSettings.Options(), key -> Color.BLACK));

        var component = renderer.getTreeCellRendererComponent(new JTree(), node, false, true, leaf, 0, false);

        assertSame(cell, component);
        assertEquals(expected, label.getCharSequence(false).toString());
    }
}
