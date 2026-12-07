package edu.cpsc488.brainfeed.reading;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

// A stored picture is checked again before it's shown: upload.wikimedia.org only, sane sizes,
// a free license, a clean credit and a file page link we build ourselves.
class WikiImageTest {

    static final String URL = "https://upload.wikimedia.org/wikipedia/commons/thumb/5/55/Photosynthesis_en.svg/"
            + "960px-Photosynthesis_en.svg.png";

    static WikiImage image(String url) {
        return WikiImage.of(url, 640, 640, "CC BY-SA 4.0", "At09kg", "Photosynthesis en.svg");
    }

    @Test
    void aGoodPictureIsKeptWithItsFilePage() {
        WikiImage image = image(URL);
        assertNotNull(image);
        assertEquals("https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg", image.filePage());
        assertNotNull(image("https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg"));
    }

    @Test
    void anyOtherAddressIsRefused() {
        for (String url : new String[]{
                URL.replace("https:", "http:"),
                URL.replace("upload.wikimedia.org", "upload.wikimedia.org.evil.example.com"),
                URL.replace("upload.wikimedia.org", "thumb.wikimedia.org"),
                URL + "?x=1",
                URL + "#x",
                URL.replace("/5/55/", "/5/55/../../"),
                URL.replace("Photosynthesis_en.svg/", "Photosynthesis en.svg/"),
                "https://upload.wikimedia.org/wikipedia/en/5/55/Local.jpg",
                "javascript:alert(1)",
                "",
                null,
        }) {
            assertNull(image(url), String.valueOf(url));
        }
    }

    @Test
    void sizesLicensesCreditsAndNamesAreChecked() {
        assertNull(WikiImage.of(URL, 0, 640, "CC BY-SA 4.0", null, "Photosynthesis en.svg"));
        assertNull(WikiImage.of(URL, 640, 5000, "CC BY-SA 4.0", null, "Photosynthesis en.svg"));
        assertNull(WikiImage.of(URL, 640, 640, "All rights reserved", null, "Photosynthesis en.svg"));
        assertNull(WikiImage.of(URL, 640, 640, null, null, "Photosynthesis en.svg"));
        assertNull(WikiImage.of(URL, 640, 640, "CC0", "bad\u0007artist", "Photosynthesis en.svg"));
        assertNull(WikiImage.of(URL, 640, 640, "CC0", "", "Photosynthesis en.svg"));
        assertNull(WikiImage.of(URL, 640, 640, "CC0", "x".repeat(151), "Photosynthesis en.svg"));
        assertNull(WikiImage.of(URL, 640, 640, "CC0", null, "a/b.svg"));
        assertNull(WikiImage.of(URL, 640, 640, "CC0", null, "File:a.svg"));
        // no artist is fine: the file page says who made it
        assertNotNull(WikiImage.of(URL, 640, 640, "Public domain", null, "Photosynthesis en.svg"));
    }

    @Test
    void namesAreEncodedSoTheyCantChangeTheLink() {
        assertEquals("A_%28b%29%2C_c%3F%23%26.jpg", WikiImage.encode("A_(b),_c?#&.jpg"));
        assertEquals("45.4_%C3%97_65.6_cm.jpg", WikiImage.encode("45.4_×_65.6_cm.jpg"));
        assertEquals("https://commons.wikimedia.org/wiki/File:Lampyridae_%2815601446146%29.jpg",
                WikiImage.filePage("Lampyridae (15601446146).jpg"));
    }
}
