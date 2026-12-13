package net.simforge.refdata.airports.service.chartfox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ChartFoxControllerTest {
    private static final String LIST = "{\"data\":{"
            + "\"0\":[{\"id\":\"00000000-0000-0000-0000-000000000000\",\"name\":\"Obstacle\",\"type\":0}],"
            + "\"6\":{\"x\":{\"id\":\"7a94b498-fcd8-4f17-80dd-a748c69c0795\",\"name\":\"ILS 06\",\"code\":null,\"type\":6,"
            + "\"meta\":[{\"type_key\":\"Runways\",\"value\":[\"06\"]}]}}}}";
    private static final String DETAIL = "{\"airport_icao\":\"EINN\",\"name\":\"ILS 06\",\"url\":\"https://publisher.test/a b.pdf\",\"updated_at\":\"2026-11-26\","
            + "\"source\":{\"copyright_statement_short\":\"&#169; Publisher\"}}";

    @TempDir
    static File folder;

    @Autowired
    private MockMvc mvc;
    @MockBean
    private ChartsConfig config;
    @MockBean
    private Http http;

    @BeforeEach
    void setUp() {
        when(config.accessKey()).thenReturn("key");
        when(config.chartFoxToken()).thenReturn("token");
        when(config.folder()).thenReturn(folder);
    }

    // every test has its own address, the limits are counted by address
    private static MockHttpServletRequestBuilder from(final String ip, final String url) {
        return get(URI.create(url)).with(request -> {
            request.setRemoteAddr(ip);
            return request;
        });
    }

    private static Http.Response ok(final byte[] body) {
        return new Http.Response(200, body, null);
    }

    @Test
    void listNeedsTheKey() throws Exception {
        mvc.perform(from("10.0.0.1", "/chartfox/v1/charts?icao=EINN")).andExpect(status().isUnauthorized());
        verifyNoInteractions(http);
    }

    @Test
    void listOfTheTabsIsKept() throws Exception {
        when(http.get(contains("airports/EINN"), eq("token"), anyInt())).thenReturn(ok(LIST.getBytes(StandardCharsets.UTF_8)));

        for (int i = 0; i < 2; i++) {
            mvc.perform(from("10.0.0.2", "/chartfox/v1/charts?icao=einn").header("Authorization", "Bearer key"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.charts.length()").value(1))
                    .andExpect(jsonPath("$.charts[0].tab").value("Appr"))
                    .andExpect(jsonPath("$.charts[0].runways[0]").value("06"));
        }
        verify(http, times(1)).get(anyString(), anyString(), anyInt());
        assertTrue(new File(folder, "EINN/list.json").isFile());
    }

    @Test
    void chartBecomesAnImage() throws Exception {
        when(http.get(contains("api.chartfox.org/v2/charts/"), eq("token"), anyInt())).thenReturn(ok(DETAIL.getBytes(StandardCharsets.UTF_8)));
        when(http.get(eq("https://publisher.test/a%20b.pdf"), isNull(), anyInt())).thenReturn(ok(pdf()));

        final String json = mvc.perform(from("10.0.0.3", "/chartfox/v1/chart?icao=einn&id=7a94b498-fcd8-4f17-80dd-a748c69c0795").header("Authorization", "Bearer key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.width").value(2000))
                .andExpect(jsonPath("$.height").value(3000))
                .andExpect(jsonPath("$.copyright").value("© Publisher"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        final URI address = URI.create(new ObjectMapper().readTree(json).get("imageUrl").asText());
        final String path = address.getRawPath() + "?" + address.getRawQuery();
        mvc.perform(from("10.0.0.3", path)).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        mvc.perform(from("10.0.0.3", path + "x")).andExpect(status().isUnauthorized());
        assertTrue(new File(folder, "EINN/7a94b498-fcd8-4f17-80dd-a748c69c0795.json").isFile());
    }

    @Test
    void sidewaysTextTurnsTheImage() throws Exception {
        final String detail = DETAIL.replace("publisher.test/a b.pdf", "publisher.test/side.pdf");
        when(http.get(contains("api.chartfox.org/v2/charts/"), eq("token"), anyInt())).thenReturn(ok(detail.getBytes(StandardCharsets.UTF_8)));
        when(http.get(eq("https://publisher.test/side.pdf"), isNull(), anyInt())).thenReturn(ok(sidewaysPdf()));

        // a portrait page with its text from the bottom to the top: the image is a landscape one
        mvc.perform(from("10.0.0.6", "/chartfox/v1/chart?icao=EINN&id=11111111-2222-3333-4444-555555555555").header("Authorization", "Bearer key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.width").value(3000))
                .andExpect(jsonPath("$.height").value(2000));
    }

    private static byte[] sidewaysPdf() throws IOException {
        try (PDDocument document = new PDDocument()) {
            final PDPage page = new PDPage(new PDRectangle(400, 600));
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 200, 50));
                content.showText("AERODROME CHART AERODROME CHART AERODROME CHART AERODROME CHART");
                content.endText();
            }
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void chartOfAnotherAirportIsNotSaved() throws Exception {
        when(http.get(contains("api.chartfox.org/v2/charts/"), eq("token"), anyInt())).thenReturn(ok(DETAIL.getBytes(StandardCharsets.UTF_8)));

        mvc.perform(from("10.0.0.5", "/chartfox/v1/chart?icao=EGGW&id=7a94b498-fcd8-4f17-80dd-a748c69c0795").header("Authorization", "Bearer key"))
                .andExpect(status().isNotFound());
        assertFalse(new File(folder, "EGGW/7a94b498-fcd8-4f17-80dd-a748c69c0795.json").exists());
    }

    @Test
    void sixthRequestOfASecondIsRefused() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(from("10.0.0.4", "/chartfox/v1/ping")).andExpect(status().isOk());
        }
        mvc.perform(from("10.0.0.4", "/chartfox/v1/ping").header("Origin", "coui://html_ui"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().exists("Access-Control-Allow-Origin"));
        mvc.perform(from("10.0.0.4", "/hello-world")).andExpect(status().isOk());
    }

    private static byte[] pdf() throws IOException {
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage(new PDRectangle(400, 600)));
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }
}
