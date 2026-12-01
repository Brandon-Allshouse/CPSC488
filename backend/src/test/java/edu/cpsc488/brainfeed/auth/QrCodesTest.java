package edu.cpsc488.brainfeed.auth;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The QR code the Account page draws must scan back to the exact otpauth:// link.
class QrCodesTest {

    @Test
    void theGridScansBackToTheLink() throws Exception {
        // several random secrets, so one lucky grid can't hide a drawing mistake
        for (int i = 0; i < 25; i++) {
            String uri = Totp.uri("test@sru.edu", Totp.newSecret());
            assertEquals(uri, scan(QrCodes.rows(uri)));
        }
    }

    @Test
    void theGridIsSquareAndOnlyOnesAndZeros() {
        List<String> rows = QrCodes.rows(Totp.uri("test@sru.edu", Totp.newSecret()));
        // QR versions are 21 + 4n modules wide
        assertEquals(1, rows.size() % 4);
        assertTrue(rows.size() >= 21);
        for (String row : rows) {
            assertEquals(rows.size(), row.length());
            assertTrue(row.matches("[01]+"));
        }
    }

    /** Draws the grid the way the page does (with the 4-module margin) and reads it with ZXing. */
    static String scan(List<String> rows) throws Exception {
        int scale = 4;
        int margin = 4;
        int size = (rows.size() + 2 * margin) * scale;
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int row = y / scale - margin;
                int col = x / scale - margin;
                boolean dark = row >= 0 && row < rows.size() && col >= 0 && col < rows.size()
                        && rows.get(row).charAt(col) == '1';
                pixels[y * size + x] = dark ? 0xff000000 : 0xffffffff;
            }
        }
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(size, size, pixels)));
        return new QRCodeReader().decode(bitmap, Map.of(DecodeHintType.PURE_BARCODE, true)).getText();
    }
}
