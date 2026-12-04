package nextcp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestMcpConfigMigration {

    @TempDir
    Path dataDir;

    @Test
    void preservesLegacyMcpSelectionsAndDropsModelCredentialsOnSave() throws IOException {
        Path configFile = dataDir.resolve("nextcp2config.json");
        Files.writeString(configFile, """
            {
                "applicationConfig": {},
                "aiConfig": {
                    "aiApiKey": "obsolete-test-key",
                    "selectedRendererUdn": "renderer",
                    "selectedServerUdn": "server"
                }
            }
            """);

        FileConfigPersistence persistence = readConfig();
        assertEquals("renderer", persistence.getConfig().mcpConfig.selectedRendererUdn);
        assertEquals("server", persistence.getConfig().mcpConfig.selectedServerUdn);

        persistence.writeConfig();
        String persisted = Files.readString(configFile);
        assertFalse(persisted.contains("aiConfig"));
        assertFalse(persisted.contains("obsolete-test-key"));
        var savedSelection = readConfig().getConfig().mcpConfig;
        assertEquals("renderer", savedSelection.selectedRendererUdn);
        assertEquals("server", savedSelection.selectedServerUdn);
    }

    @Test
    void keepsCurrentMcpSelectionsWhenLegacySettingsAreStillPresent() throws IOException {
        Files.writeString(dataDir.resolve("nextcp2config.json"), """
            {
                "applicationConfig": {},
                "mcpConfig": {"selectedRendererUdn": "current"},
                "aiConfig": {"selectedRendererUdn": "legacy"}
            }
            """);

        assertEquals("current", readConfig().getConfig().mcpConfig.selectedRendererUdn);
    }

    private FileConfigPersistence readConfig() {
        String previousConfigFile = System.getProperty("configFile");
        String previousDataDir = System.getProperty("nextcp.dataDir");
        System.setProperty("configFile", dataDir.resolve("nextcp2config.json").toString());
        System.setProperty("nextcp.dataDir", dataDir.toString());
        try {
            return new FileConfigPersistence();
        } finally {
            restoreProperty("configFile", previousConfigFile);
            restoreProperty("nextcp.dataDir", previousDataDir);
        }
    }

    private static void restoreProperty(String name, String previousValue) {
        if (previousValue == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, previousValue);
        }
    }
}
