package net.simforge.refdata.airports.service.chartfox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Value;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Predicate;

/**
 * The charts: the list and the detail come from ChartFox, the PDF from the publisher of the chart, the panel gets a PNG
 * of the first page. Everything is kept on the disk, a folder per airport (list.json and <id>.json: the answers of ChartFox
 * as they came, for 24 h; <id>_<version>.png: until the chart changes), and both ways out are queues with one request a second.
 * The requests are described in docs/charts.md of the G7 repository.
 */
@Component
public class ChartService {
    private static final Logger logger = LoggerFactory.getLogger(ChartService.class);

    private static final String API = "https://api.chartfox.org/v2/";
    private static final long KEPT_MS = 24 * 60 * 60 * 1000L;
    private static final long INTERVAL_MS = 1000;
    private static final long WAIT_MS = 30_000;
    private static final int MAX_JSON_BYTES = 5 * 1024 * 1024;
    private static final int MAX_PDF_BYTES = 10 * 1024 * 1024;
    private static final int MAX_PAGES_OF_LIST = 10;
    private static final int WIDTH_PX = 1600;
    private static final int MAX_HEIGHT_PX = 5000;
    private static final int RENDERING = 2; // a new number when the images are made differently: the old ones are made anew
    private static final int LETTERS_TO_TURN = 50;

    // Java 8 smooths the edges with an old rasterizer, 10 times slower than Marlin on a chart with terrain (thousands of
    // small fills). To be set before the first drawing; a Java without Marlin keeps its own one (the log tells which).
    static {
        if (System.getProperty("sun.java2d.renderer") == null) {
            System.setProperty("sun.java2d.renderer", "sun.java2d.marlin.MarlinRenderingEngine");
        }
    }

    private final ChartsConfig config;
    private final Http http;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PacedQueue chartFoxQueue = new PacedQueue("chartfox-queue", INTERVAL_MS);
    private final PacedQueue pdfQueue = new PacedQueue("chart-pdf-queue", INTERVAL_MS);

    @Autowired
    public ChartService(final ChartsConfig config, final Http http) {
        this.config = config;
        this.http = http;
    }

    @Value
    private static class Detail {
        String name;
        String url;
        boolean requiresPreauth;
        String version;
        String copyright;
    }

    @Value
    public static class Image {
        String name;
        String version;
        int width;
        int height;
        String copyright;
    }

    /**
     * The chart with its image ready on the disk.
     */
    public Image image(final String icao, final String id) {
        final long deadline = System.currentTimeMillis() + WAIT_MS;
        final Detail detail = detail(icao, id);
        final File file = imageFile(icao, id, detail.getVersion());
        if (!file.isFile()) {
            if (detail.isRequiresPreauth() || detail.getUrl() == null) {
                throw ChartException.sourceFailed("The publisher does not give this chart without authorisation");
            }
            pdfQueue.run("image " + file.getName(), () -> {
                if (!file.isFile()) {
                    render(id, detail, file);
                }
                return null;
            }, deadline - System.currentTimeMillis());
        }
        final int[] size = sizeOf(file);
        return new Image(detail.getName(), detail.getVersion(), size[0], size[1], detail.getCopyright());
    }

    File imageFile(final String icao, final String id, final String version) {
        return new File(airportFolder(icao), id + "_" + version + ".png");
    }

    private File airportFolder(final String icao) {
        return new File(config.folder(), icao);
    }

    public List<ChartDto> list(final String icao) {
        final List<ChartDto> charts = new ArrayList<>();
        String url = API + "airports/" + icao + "/charts/grouped";
        for (int page = 0; url != null && page < MAX_PAGES_OF_LIST; page++) {
            final File file = new File(airportFolder(icao), "list" + (page == 0 ? "" : "_" + (page + 1)) + ".json");
            final JsonNode json = answer(file, url, "{}", any -> true); // {}: ChartFox does not know the airport, this is kept too
            for (final JsonNode group : json.path("data")) { // by type; a group is a list or an object
                for (final JsonNode chart : group) {
                    final String tab = tabOf(chart.path("type").asInt(0));
                    if (tab != null) {
                        charts.add(new ChartDto(chart.path("id").asText(), tab, chart.path("name").asText(), text(chart.path("code")), runwaysOf(chart)));
                    }
                }
            }
            final String next = text(json.path("meta").path("next_page_url"));
            url = next != null && next.startsWith(API) ? next : null;
        }
        return charts;
    }

    private static String tabOf(final int type) {
        switch (type) {
            case 3:
                return "Aprt";
            case 4:
                return "SID";
            case 5:
                return "STAR";
            case 6:
            case 7:
                return "Appr";
            default:
                return null;
        }
    }

    private static List<String> runwaysOf(final JsonNode chart) {
        final List<String> runways = new ArrayList<>();
        for (final JsonNode meta : chart.path("meta")) {
            if ("Runways".equals(meta.path("type_key").asText())) {
                meta.path("value").forEach(value -> runways.add(value.asText()));
            }
        }
        return runways;
    }

    private Detail detail(final String icao, final String id) {
        // a chart of another airport is not saved into the folder of this one
        final JsonNode json = answer(new File(airportFolder(icao), id + ".json"), API + "charts/" + id, null,
                answer -> icao.equals(answer.path("airport_icao").asText()));
        if (json == null) {
            throw ChartException.notFound("ChartFox has no such chart of this airport");
        }
        final String url = text(json.path("url"));
        final String copyright = text(json.path("source").path("copyright_statement_short"));
        return new Detail(
                json.path("name").asText(),
                url != null ? url.replace(" ", "%20") : null,
                json.path("requires_preauth").asBoolean(false),
                hash(RENDERING + "|" + url + "|" + json.path("updated_at").asText()),
                copyright != null ? HtmlUtils.htmlUnescape(copyright) : null);
    }

    /**
     * The answer of ChartFox: from the file when it is not older than 24 h, else asked (through the queue) and saved.
     *
     * @param notFound what stands for the answer 404, null when it is not an answer to keep
     * @param expected an answer that does not pass is not saved
     * @return null when ChartFox answers 404 and notFound is null, or when the answer is not the expected one
     */
    private JsonNode answer(final File file, final String url, final String notFound, final Predicate<JsonNode> expected) {
        final JsonNode kept = fresh(file);
        if (kept != null) {
            return kept;
        }
        final long queued = System.currentTimeMillis();
        return chartFoxQueue.run(file.getPath(), () -> {
            final JsonNode savedMeanwhile = fresh(file);
            if (savedMeanwhile != null) {
                return savedMeanwhile;
            }
            final long started = System.currentTimeMillis();
            logger.info("ChartFox: asking {} (waited {} ms in the queue)", url, started - queued);
            byte[] body = chartFox(url);
            logger.info("ChartFox: {} in {} ms", body != null ? body.length + " bytes" : "404", System.currentTimeMillis() - started);
            if (body == null) {
                if (notFound == null) {
                    return null;
                }
                body = notFound.getBytes(StandardCharsets.UTF_8);
            }
            final JsonNode json = objectMapper.readTree(body); // only what can be read is saved
            if (!expected.test(json)) {
                return null;
            }
            save(file, body);
            return json;
        }, WAIT_MS);
    }

    private JsonNode fresh(final File file) {
        if (!file.isFile() || System.currentTimeMillis() - file.lastModified() >= KEPT_MS) {
            return null;
        }
        try {
            return objectMapper.readTree(file);
        } catch (IOException e) {
            logger.warn("Unable to read {}: {}", file, e.toString());
            return null;
        }
    }

    private static void save(final File file, final byte[] body) throws IOException {
        Files.createDirectories(file.getParentFile().toPath());
        final File temporary = new File(file.getParentFile(), file.getName() + ".tmp");
        Files.write(temporary.toPath(), body);
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * @return null when ChartFox answers 404
     */
    private byte[] chartFox(final String url) {
        final String token = config.chartFoxToken();
        if (token == null || token.trim().isEmpty()) {
            throw ChartException.unavailable("ChartFox is not connected", null);
        }
        final Http.Response response;
        try {
            response = http.get(url, token.trim(), MAX_JSON_BYTES);
        } catch (IOException e) {
            logger.warn("ChartFox request {} failed: {}", url, e.toString());
            throw ChartException.unavailable("ChartFox does not answer", 10);
        }
        if (response.status == 200) {
            return response.body;
        }
        if (response.status == 404) {
            return null;
        }
        logger.warn("ChartFox request {} answered {}", url, response.status);
        if (response.status == 429) {
            final int seconds = response.retryAfterSeconds != null ? response.retryAfterSeconds : 60;
            chartFoxQueue.pause(seconds * 1000L);
            throw ChartException.unavailable("The limit of ChartFox is reached", seconds);
        }
        throw ChartException.unavailable("ChartFox answered " + response.status, null);
    }

    private void render(final String id, final Detail detail, final File file) {
        try {
            final long started = System.currentTimeMillis();
            logger.info("Chart {}: downloading the PDF {}", id, detail.getUrl());
            final Http.Response response = http.get(detail.getUrl(), null, MAX_PDF_BYTES);
            final long downloaded = System.currentTimeMillis();
            logger.info("Chart {}: downloaded, status {}, {} bytes in {} ms; rendering", id, response.status, response.body.length, downloaded - started);
            if (response.status != 200) {
                throw new IOException("The publisher answered " + response.status);
            }
            final File folder = file.getParentFile();
            Files.createDirectories(folder.toPath());
            final File temporary = new File(folder, file.getName() + ".tmp");
            try (PDDocument document = Loader.loadPDF(response.body)) {
                final PDPage page = document.getPage(0);
                final boolean rotated = page.getRotation() % 180 != 0;
                final float width = rotated ? page.getCropBox().getHeight() : page.getCropBox().getWidth();
                final float height = rotated ? page.getCropBox().getWidth() : page.getCropBox().getHeight();
                final float scale = Math.min(WIDTH_PX / width, MAX_HEIGHT_PX / height);
                final DirectionsRenderer renderer = new DirectionsRenderer(document);
                final BufferedImage image = renderer.renderImage(0, scale, ImageType.RGB);
                final long rendered = System.currentTimeMillis();
                logger.info("Chart {}: rendered {}x{} in {} ms (Java {}, {})", id, image.getWidth(), image.getHeight(), rendered - downloaded,
                        System.getProperty("java.version"), rasterizer());
                final int turn = renderer.turn(page.getRotation());
                final BufferedImage result = turned(image, turn);
                final long checked = System.currentTimeMillis();
                logger.info("Chart {}: turn {} in {} ms; saving the PNG", id, turn, checked - rendered);
                ImageIO.write(result, "png", temporary);
                logger.info("Chart {}: PNG saved, {} bytes in {} ms", id, temporary.length(), System.currentTimeMillis() - checked);
            }
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            deleteOtherVersions(id, file);
            logger.info("Chart {}: ready in {} ms", id, System.currentTimeMillis() - started);
        } catch (IOException | RuntimeException e) {
            logger.warn("Chart {} from {} failed: {}", id, detail.getUrl(), e.toString());
            throw ChartException.sourceFailed("The chart could not be taken from its publisher");
        }
    }

    private static String rasterizer() {
        try {
            return Class.forName("sun.java2d.pipe.RenderingEngine").getMethod("getInstance").invoke(null).getClass().getSimpleName();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "unknown rasterizer";
        }
    }

    /**
     * Some charts are drawn sideways on their page, with nothing in the file saying so. Their text tells it: when most letters
     * of the page, as it is rendered, are turned the same way, the image is turned back. A scanned chart has no letters and
     * stays as it is. The letters are counted while the page is drawn.
     */
    private static class DirectionsRenderer extends PDFRenderer {
        private final int[] letters = new int[4]; // by the direction of the text on the page, quarter turns counterclockwise
        private int all;

        DirectionsRenderer(final PDDocument document) {
            super(document);
        }

        @Override
        protected PageDrawer createPageDrawer(final PageDrawerParameters parameters) throws IOException {
            return new PageDrawer(parameters) {
                @Override
                protected void showGlyph(final Matrix matrix, final PDFont font, final int code, final Vector displacement) throws IOException {
                    final String letter = font.toUnicode(code);
                    if (letter == null || !letter.trim().isEmpty()) {
                        final double direction = Math.toDegrees(Math.atan2(matrix.getShearY(), matrix.getScaleX()));
                        final long quarter = Math.round(direction / 90);
                        if (Math.abs(direction - quarter * 90) < 1) {
                            letters[(int) Math.floorMod(quarter, 4L)]++;
                        }
                        all++;
                    }
                    super.showGlyph(matrix, font, code, displacement);
                }
            };
        }

        /**
         * @param rotation the rotation of the page, the renderer has already applied it
         * @return how far to turn the image clockwise: 0, 90, 180 or 270 degrees
         */
        int turn(final int rotation) {
            for (int quarter = 0; quarter < 4; quarter++) {
                if (letters[quarter] >= LETTERS_TO_TURN && letters[quarter] * 2 > all) {
                    return Math.floorMod(quarter * 90 - rotation, 360);
                }
            }
            return 0;
        }
    }

    private static BufferedImage turned(final BufferedImage image, final int degrees) {
        if (degrees == 0) {
            return image;
        }
        final int width = image.getWidth();
        final int height = image.getHeight();
        final boolean sideways = degrees != 180;
        final BufferedImage result = new BufferedImage(sideways ? height : width, sideways ? width : height, BufferedImage.TYPE_INT_RGB);
        final Graphics2D graphics = result.createGraphics();
        graphics.translate(degrees == 270 ? 0 : result.getWidth(), degrees == 90 ? 0 : result.getHeight());
        graphics.rotate(Math.toRadians(degrees));
        graphics.drawImage(image, 0, 0, null);
        graphics.dispose();
        return result;
    }

    private static void deleteOtherVersions(final String id, final File current) {
        final File[] old = current.getParentFile().listFiles((folder, name) -> name.startsWith(id + "_") && !name.equals(current.getName()));
        if (old != null) {
            for (final File file : old) {
                if (!file.delete()) {
                    logger.warn("Unable to delete {}", file);
                }
            }
        }
    }

    private static int[] sizeOf(final File file) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
            final ImageReader reader = ImageIO.getImageReaders(in).next();
            try {
                reader.setInput(in);
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read " + file, e);
        }
    }

    private static String text(final JsonNode node) {
        return node.isTextual() ? node.asText() : null;
    }

    private static String hash(final String value) {
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return String.format("%016x", ByteBuffer.wrap(digest).getLong());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
