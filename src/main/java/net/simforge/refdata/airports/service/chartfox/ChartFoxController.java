package net.simforge.refdata.airports.service.chartfox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The charts for the panel. The list and the chart need the charts key; the image has a signed address that lives
 * for an hour, because an {@code <img>} cannot send a header.
 */
@RestController
@RequestMapping("/chartfox/v1")
@CrossOrigin(exposedHeaders = "Retry-After")
public class ChartFoxController {
    private static final Logger logger = LoggerFactory.getLogger(ChartFoxController.class);
    private static final Pattern ICAO = Pattern.compile("[A-Z0-9]{4}");
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern VERSION = Pattern.compile("[0-9a-f]{16}");
    private static final long IMAGE_ADDRESS_SECONDS = 3600;

    private final ChartsConfig config;
    private final ChartService chartService;

    @Autowired
    public ChartFoxController(final ChartsConfig config, final ChartService chartService) {
        this.config = config;
        this.chartService = chartService;
    }

    @GetMapping("/ping")
    public String ping() {
        return "chartfox 1";
    }

    @GetMapping("/charts")
    public Map<String, Object> charts(@RequestParam final String icao,
                                      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) final String authorization) {
        authorize(authorization);
        final String code = code(icao);
        final long started = System.currentTimeMillis();
        logger.info("Request: charts of {}", code);
        final List<ChartDto> charts = chartService.list(code);
        logger.info("Answer: {} charts of {} in {} ms", charts.size(), code, System.currentTimeMillis() - started);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("icao", code);
        result.put("charts", charts);
        return result;
    }

    @GetMapping("/chart")
    public Map<String, Object> chart(@RequestParam final String icao,
                                     @RequestParam final String id,
                                     @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) final String authorization) {
        final String key = authorize(authorization);
        final String code = code(icao);
        if (!ID.matcher(id).matches()) {
            throw ChartException.badRequest("Not a chart id");
        }
        final long started = System.currentTimeMillis();
        logger.info("Request: chart {} of {}", id, code);
        final ChartService.Image image = chartService.image(code, id);
        logger.info("Answer: chart {} of {}, {}x{} in {} ms", id, code, image.getWidth(), image.getHeight(), System.currentTimeMillis() - started);
        final long expires = System.currentTimeMillis() / 1000 + IMAGE_ADDRESS_SECONDS;

        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("name", image.getName());
        result.put("imageUrl", ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/chartfox/v1/chart/image")
                .queryParam("icao", code)
                .queryParam("id", id)
                .queryParam("v", image.getVersion())
                .queryParam("expires", expires)
                .queryParam("signature", sign(key, code, id, image.getVersion(), expires))
                .toUriString());
        result.put("width", image.getWidth());
        result.put("height", image.getHeight());
        result.put("copyright", image.getCopyright());
        return result;
    }

    @GetMapping("/chart/image")
    public ResponseEntity<Resource> image(@RequestParam final String icao,
                                          @RequestParam final String id,
                                          @RequestParam final String v,
                                          @RequestParam final long expires,
                                          @RequestParam final String signature) {
        final String key = config.accessKey();
        if (key == null || key.isEmpty()
                || !ICAO.matcher(icao).matches() || !ID.matcher(id).matches() || !VERSION.matcher(v).matches()
                || expires < System.currentTimeMillis() / 1000
                || !equal(sign(key, icao, id, v, expires), signature)) {
            throw ChartException.unauthorized("Wrong or old address");
        }
        final File file = chartService.imageFile(icao, id, v);
        if (!file.isFile()) {
            throw ChartException.notFound("No such image, ask for the chart again");
        }
        logger.info("Request: image of chart {} of {}, {} bytes from the disk", id, icao, file.length());
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(IMAGE_ADDRESS_SECONDS, TimeUnit.SECONDS).cachePrivate())
                .body(new FileSystemResource(file));
    }

    @ExceptionHandler(ChartException.class)
    public ResponseEntity<Map<String, String>> error(final ChartException e) {
        logger.info("Answer: {} {}: {}", e.getStatus().value(), e.getCode(), e.getMessage());
        final Map<String, String> body = new LinkedHashMap<>();
        body.put("error", e.getCode());
        body.put("message", e.getMessage());
        final ResponseEntity.BodyBuilder response = ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON);
        if (e.getRetryAfterSeconds() != null) {
            response.header("Retry-After", String.valueOf(e.getRetryAfterSeconds()));
        }
        return response.body(body);
    }

    private static String code(final String icao) {
        final String code = icao.toUpperCase(Locale.ROOT);
        if (!ICAO.matcher(code).matches()) {
            throw ChartException.badRequest("Not an ICAO code");
        }
        return code;
    }

    /**
     * @return the charts key
     */
    private String authorize(final String authorization) {
        final String key = config.accessKey();
        if (key == null || key.isEmpty()) {
            throw ChartException.unavailable("The charts are not set up", null);
        }
        if (authorization == null || !equal("Bearer " + key, authorization)) {
            throw ChartException.unauthorized("No or wrong charts key");
        }
        return key;
    }

    private static boolean equal(final String expected, final String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String sign(final String key, final String icao, final String id, final String version, final long expires) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal((icao + "|" + id + "|" + version + "|" + expires).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
