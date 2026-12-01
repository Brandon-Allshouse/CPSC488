package edu.cpsc488.brainfeed.auth;

import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Turns the otpauth:// link into a QR code's grid of squares, one string per row ('1' dark,
 * '0' light). The page draws the grid as SVG rectangles, so there's no image to generate, no
 * HTML to inject and no Content-Security-Policy change. The secret never leaves our server for a
 * third-party QR service.
 */
final class QrCodes {

    /** Static helpers only. */
    private QrCodes() {
    }

    /** The QR code for {@code text}, top row first, each row a string of '1' (dark) and '0' (light). */
    static List<String> rows(String text) {
        ByteMatrix matrix;
        try {
            // M recovers from about 15% damage, plenty for a code on a screen, and keeps it small.
            matrix = Encoder.encode(text, ErrorCorrectionLevel.M, Map.of(EncodeHintType.CHARACTER_SET, "UTF-8"))
                    .getMatrix();
        } catch (WriterException e) {
            throw new IllegalStateException("Couldn't make a QR code.", e);
        }
        List<String> rows = new ArrayList<>(matrix.getHeight());
        for (int y = 0; y < matrix.getHeight(); y++) {
            StringBuilder row = new StringBuilder(matrix.getWidth());
            for (int x = 0; x < matrix.getWidth(); x++) {
                row.append(matrix.get(x, y) == 1 ? '1' : '0');
            }
            rows.add(row.toString());
        }
        return rows;
    }
}
