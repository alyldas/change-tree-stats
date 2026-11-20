package dev.changetreestats;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.ColorPanel;
import com.intellij.ui.TitledSeparator;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.swing.JComponent;
import javax.swing.JPanel;

public final class StatsConfigurable implements SearchableConfigurable {
    private final StatsSettings.Options options;
    private final Map<StatsView, JBCheckBox> viewBoxes = new EnumMap<>(StatsView.class);

    private final ComboBox<String> detail =
            new ComboBox<>(new String[] {"Files and folder totals", "Files only"});
    private final JBCheckBox zeros = new JBCheckBox("Show zero counts");
    private final ComboBox<String> palette =
            new ComboBox<>(new String[] {"IDE color scheme", "Custom colors"});

    private final ColorPanel added = new ColorPanel();
    private final ColorPanel deleted = new ColorPanel();
    private final JPanel swatches = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(8), 0));

    public StatsConfigurable() {
        this(StatsSettings.options());
    }

    StatsConfigurable(StatsSettings.Options options) {
        this.options = options;
        for (var view : StatsView.values()) {
            viewBoxes.put(view, new JBCheckBox(view.label));
        }
        detail.setMinimumAndPreferredWidth(200);
        palette.setMinimumAndPreferredWidth(200);
        addSwatch("Added (+)", added);
        addSwatch("Deleted (−)", deleted);
        palette.addActionListener(event -> updateColorControls());
    }

    @Override
    public String getId() {
        return "dev.changetreestats";
    }

    @Override
    public String getDisplayName() {
        return "Change Tree Stats";
    }

    private void addSwatch(String name, ColorPanel panel) {
        var label = new JBLabel(name);
        label.setLabelFor(panel);
        panel.setPreferredSize(JBUI.size(68, 24));
        swatches.add(label);
        swatches.add(panel);
    }

    @Override
    public JComponent createComponent() {
        reset();
        var views = new JPanel(new GridLayout(0, 2, JBUI.scale(16), JBUI.scale(2)));
        viewBoxes.values().forEach(views::add);

        return FormBuilder.createFormBuilder()
                .addComponent(new TitledSeparator("Views"))
                .addComponent(hint("Project shows local changes. VCS views use the selected revisions."))
                .addComponent(views)
                .addComponent(new TitledSeparator("Counts"), 16)
                .addLabeledComponent("VCS trees:", detail)
                .addComponent(zeros)
                .addComponent(hint("Hide zero counts to show just the side that changed."))
                .addComponent(new TitledSeparator("Colors"), 16)
                .addLabeledComponent("Palette:", palette)
                .addComponent(hint("IDE colors follow the editor’s added and deleted line markers."))
                .addComponent(swatches)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
    }

    private static JBLabel hint(String text) {
        return new JBLabel(text, UIUtil.ComponentStyle.SMALL, UIUtil.FontColor.BRIGHTER);
    }

    private Set<StatsView> disabledViews() {
        Set<StatsView> disabled = new HashSet<>();
        for (var entry : viewBoxes.entrySet()) {
            if (!entry.getValue().isSelected()) {
                disabled.add(entry.getKey());
            }
        }
        return disabled;
    }

    private boolean customColors() {
        return palette.getSelectedIndex() == 1;
    }

    private void updateColorControls() {
        swatches.setVisible(customColors());
        swatches.revalidate();
    }

    @Override
    public void reset() {
        viewBoxes.forEach((view, box) -> box.setSelected(options.shows(view)));

        detail.setSelectedIndex(options.showFolderTotals ? 0 : 1);
        zeros.setSelected(options.showZeroCounts);
        palette.setSelectedIndex(options.useCustomColors ? 1 : 0);
        added.setSelectedColor(new Color(options.addedRgb));
        deleted.setSelectedColor(new Color(options.deletedRgb));
        updateColorControls();
    }

    @Override
    public boolean isModified() {
        return !disabledViews().equals(options.disabledViews)
                || (detail.getSelectedIndex() == 0) != options.showFolderTotals
                || zeros.isSelected() != options.showZeroCounts
                || customColors() != options.useCustomColors
                || !new Color(options.addedRgb).equals(added.getSelectedColor())
                || !new Color(options.deletedRgb).equals(deleted.getSelectedColor());
    }

    @Override
    public void apply() {
        options.disabledViews = disabledViews();
        options.showFolderTotals = detail.getSelectedIndex() == 0;
        options.showZeroCounts = zeros.isSelected();
        options.useCustomColors = customColors();
        options.addedRgb = added.getSelectedColor().getRGB() & 0xFFFFFF;
        options.deletedRgb = deleted.getSelectedColor().getRGB() & 0xFFFFFF;
        ApplicationManager.getApplication()
                .getMessageBus()
                .syncPublisher(StatsSettings.Listener.TOPIC)
                .settingsChanged();
    }
}
