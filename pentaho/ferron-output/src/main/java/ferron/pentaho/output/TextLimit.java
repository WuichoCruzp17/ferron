package ferron.pentaho.output;

/** One resolved destination limit. Units are fixed before processing any rows. */
final class TextLimit {
    enum Unit { CODE_POINTS, UTF16_UNITS, UTF8_BYTES, CP1252_BYTES }

    private final java.nio.charset.CharsetEncoder encoder;
    final int maximum;
    final Unit unit;

    TextLimit(int maximum, Unit unit) {
        this.maximum = maximum;
        this.unit = unit;
        // Each step copy owns its limits and processes rows on a single thread.
        encoder = unit == Unit.CP1252_BYTES ? java.nio.charset.Charset.forName("windows-1252").newEncoder() : null;
    }

    // Return zero when within bounds. Measure the entire value only for diagnostics.
    long excessLength(String text) {
        int n = text.length();
        if (unit == Unit.UTF16_UNITS) return n > maximum ? n : 0;
        if (unit == Unit.CODE_POINTS) {
            if (n <= maximum) return 0;
            int points = text.codePointCount(0, n);
            return points > maximum ? points : 0;
        }
        if (unit == Unit.CP1252_BYTES) {
            if (n <= maximum) return 0;
            // Do not guess how a driver substitutes characters outside the code page.
            return encoder.canEncode(text) ? n : 0;
        }
        if (n <= maximum / 3) return 0;
        long bytes = 0;
        for (int i = 0; i < n; ) {
            int cp = text.codePointAt(i);
            // Unpaired surrogates are encoding errors, not length violations.
            if (cp >= 0xD800 && cp <= 0xDFFF) return 0;
            bytes += cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
            i += Character.charCount(cp);
        }
        return bytes > maximum ? bytes : 0;
    }
}
