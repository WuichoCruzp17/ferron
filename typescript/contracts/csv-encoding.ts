
/**
 * Supported CSV input encodings.
 *
 * Auto detects supported byte order marks (BOM)
 * and falls back to UTF-8 when no BOM is present.
 */
export const CsvEncoding = {
    Utf8: 'Utf8',
    Windows1252: 'Windows1252',
    Utf16Le: 'Utf16Le',
    Utf16Be: 'Utf16Be',
    Auto: 'Auto',
} as const;

export type CsvEncoding =
    typeof CsvEncoding[keyof typeof CsvEncoding];
