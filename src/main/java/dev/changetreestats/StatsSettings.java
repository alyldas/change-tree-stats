package dev.changetreestats;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.messages.Topic;
import com.intellij.util.xmlb.XmlSerializerUtil;
import java.util.HashSet;
import java.util.Set;

@Service
@State(name = "ChangeTreeStats", storages = @Storage("changeTreeStats.xml"))
public final class StatsSettings implements PersistentStateComponent<StatsSettings.Options> {
    public static final class Options {
        // New views are enabled by default, even when an existing settings file is loaded.
        public Set<StatsView> disabledViews = new HashSet<>();

        public boolean showFolderTotals = true;
        public boolean showZeroCounts = true;
        public boolean useCustomColors;
        public int addedRgb = 0x238636;
        public int deletedRgb = 0xDA3633;

        public boolean shows(StatsView view) {
            return !disabledViews.contains(view);
        }
    }

    public interface Listener {
        Topic<Listener> TOPIC = Topic.create("Change tree statistics settings", Listener.class);

        void settingsChanged();
    }

    private final Options options = new Options();

    static Options options() {
        return ApplicationManager.getApplication().getService(StatsSettings.class).getState();
    }

    @Override
    public Options getState() {
        return options;
    }

    @Override
    public void loadState(Options state) {
        // Open settings pages keep a reference to this bean.
        XmlSerializerUtil.copyBean(state, options);
    }
}
