package dev.changetreestats;

import com.intellij.ide.projectView.PresentationData;
import com.intellij.ui.SimpleTextAttributes;
import java.awt.Color;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProjectFileDecoratorTest {
    @ParameterizedTest(name = "имя уже оформлено: {0}")
    @ValueSource(booleans = {false, true})
    void preservesFileNameAndAppendsCountsOnce(boolean decorated) {
        var data = new PresentationData();
        data.setPresentableText("Sample.php");
        if (decorated) {
            data.addText("Sample.php", SimpleTextAttributes.GRAYED_ATTRIBUTES);
        }
        var colors = LineColors.resolve(new StatsSettings.Options(), key -> Color.RED);

        ProjectFileDecorator.appendCounts(data, "Sample.php", Color.BLUE, new LineStats(0, 3), colors, false);

        var fragments = data.getColoredText();
        assertEquals(List.of("Sample.php", "  −3"), fragments.stream().map(part -> part.getText()).toList());
        assertEquals(Color.RED, fragments.get(1).getAttributes().getFgColor());
    }
}
