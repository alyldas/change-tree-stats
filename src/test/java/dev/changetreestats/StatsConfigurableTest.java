package dev.changetreestats;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.ColorPanel;
import com.intellij.util.ui.UIUtil;
import java.awt.Color;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatsConfigurableTest {
    @Test
    void switchingPalettesPreservesBothSwatchesUntilReset() throws Exception {
        SwingUtilities.invokeAndWait(
                () -> {
                    var service = new StatsSettings();
                    var options = service.getState();
                    var settings = new StatsConfigurable(service);
                    var page = settings.createComponent();
                    var palette =
                            UIUtil.findComponentsOfType(page, ComboBox.class).stream()
                                    .filter(box -> "IDE color scheme".equals(box.getSelectedItem()))
                                    .findFirst()
                                    .orElseThrow();
                    var colors = UIUtil.findComponentsOfType(page, ColorPanel.class);
                    assertEquals(2, colors.size());
                    assertFalse(colors.get(0).getParent().isVisible());
                    assertFalse(settings.isModified());

                    palette.setSelectedItem("Custom colors");
                    assertTrue(colors.get(0).getParent().isVisible());
                    colors.get(0).setSelectedColor(Color.BLUE);
                    colors.get(1).setSelectedColor(Color.YELLOW);
                    palette.setSelectedItem("IDE color scheme");
                    palette.setSelectedItem("Custom colors");
                    assertEquals(Color.BLUE, colors.get(0).getSelectedColor());
                    assertEquals(Color.YELLOW, colors.get(1).getSelectedColor());
                    assertTrue(settings.isModified());

                    settings.reset();
                    assertFalse(settings.isModified());
                    assertEquals(new Color(options.addedRgb), colors.get(0).getSelectedColor());
                    assertEquals(new Color(options.deletedRgb), colors.get(1).getSelectedColor());
                });
    }
}
