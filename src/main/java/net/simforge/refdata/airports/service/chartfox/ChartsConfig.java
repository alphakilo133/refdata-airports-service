package net.simforge.refdata.airports.service.chartfox;

import com.fasterxml.jackson.databind.ObjectMapper;
import net.simforge.commons.legacy.misc.Settings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;

/**
 * The settings of the charts: simforge.properties, and the token in chartfox-token.json next to it. The secrets live on the server only.
 */
@Component
public class ChartsConfig {
    private static final Logger logger = LoggerFactory.getLogger(ChartsConfig.class);
    private static final String TOKEN_FILE = "chartfox-token.json";

    public String accessKey() {
        return Settings.get("charts.access.key");
    }

    /**
     * The access_token of chartfox-token.json (the file made by the login), null when there is none. The file is read on every
     * use, a new one needs no restart.
     */
    public String chartFoxToken() {
        // the folders where Settings looks for simforge.properties, in the same order
        for (final String folder : new String[]{System.getProperty("simforge.settings"), System.getProperty("user.home"), "."}) {
            if (folder != null && new File(folder, TOKEN_FILE).isFile()) {
                return accessTokenOf(new File(folder, TOKEN_FILE));
            }
        }
        return null;
    }

    static String accessTokenOf(final File file) {
        try {
            return new ObjectMapper().readTree(file).path("access_token").asText(null);
        } catch (IOException e) {
            logger.warn("Unable to read {}: {}", file, e.getClass().getSimpleName()); // the text of the error may quote the file
            return null;
        }
    }

    /**
     * Where everything from ChartFox and the publishers is kept: {airports.storage.root}/chartfox.
     */
    public File folder() {
        final String setting = Settings.get("airports.storage.root");
        String root = setting != null ? setting : "~/simforge/airports-storage";
        if (root.startsWith("~")) {
            root = System.getProperty("user.home") + root.substring(1);
        }
        return new File(root, "chartfox");
    }
}
