package com.larryfarming.persistence;

import com.larryfarming.LarryConfig;
import net.runelite.client.config.ConfigManager;

/**
 * The slice of {@link ConfigManager} that the plugin's persistence reads and writes: string
 * values in the plugin's own group, {@link LarryConfig#GROUP}.
 *
 * <p>The plugin persists only pre-encoded strings, so this needs none of ConfigManager's
 * typed overloads. The interface keeps the persistence independent of an injected client.
 */
public interface ConfigStore {

    String getRSProfileConfiguration(String key);

    void setRSProfileConfiguration(String key, String value);

    void unsetRSProfileConfiguration(String key);

    String getConfiguration(String key);

    void setConfiguration(String key, String value);

    /** The live client's store. */
    static ConfigStore of(ConfigManager configManager) {
        return new ConfigStore() {
            @Override
            public String getRSProfileConfiguration(String key) {
                return configManager.getRSProfileConfiguration(LarryConfig.GROUP, key);
            }

            @Override
            public void setRSProfileConfiguration(String key, String value) {
                configManager.setRSProfileConfiguration(LarryConfig.GROUP, key, value);
            }

            @Override
            public void unsetRSProfileConfiguration(String key) {
                configManager.unsetRSProfileConfiguration(LarryConfig.GROUP, key);
            }

            @Override
            public String getConfiguration(String key) {
                return configManager.getConfiguration(LarryConfig.GROUP, key);
            }

            @Override
            public void setConfiguration(String key, String value) {
                configManager.setConfiguration(LarryConfig.GROUP, key, value);
            }
        };
    }
}
