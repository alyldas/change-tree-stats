package dev.changetreestats;

import com.intellij.ide.projectView.PresentationData;
import com.intellij.ui.SimpleTextAttributes;
import java.awt.Color;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectFileDecoratorTest {
    @Test
    void leavesPlainFileNameAloneWhenBothCountsAreHidden() {
        var data = new PresentationData();
        data.setPresentableText("Sample.php");
        var options = new StatsSettings.Options();
        options.showZeroCounts = false;
        var style = LineStyle.resolve(options, key -> Color.RED, null);

        ProjectFileDecorator.appendCounts(data, "Sample.php", Color.BLUE, new LineStats(0, 0), style);

        assertTrue(data.getColoredText().isEmpty());
        assertEquals("Sample.php", data.getPresentableText());
    }

    @ParameterizedTest(name = "имя уже оформлено: {0}")
    @ValueSource(booleans = {false, true})
    void preservesFileNameAndAppendsCountsOnce(boolean decorated) {
        var data = new PresentationData();
        data.setPresentableText("Sample.php");
        if (decorated) {
            data.addText("Sample.php", SimpleTextAttributes.GRAYED_ATTRIBUTES);
        }
        var options = new StatsSettings.Options();
        options.showZeroCounts = false;
        var style = LineStyle.resolve(options, key -> Color.RED, null);

        ProjectFileDecorator.appendCounts(data, "Sample.php", Color.BLUE, new LineStats(0, 3), style);

        var fragments = data.getColoredText();
        assertEquals(List.of("Sample.php", "  −3"), fragments.stream().map(part -> part.getText()).toList());
        assertEquals(Color.RED, fragments.get(1).getAttributes().getFgColor());
    }
}
