
/**
 * Determines how recoverable record errors
 * are handled during CSV processing.
 */
export const CsvErrorPolicy = {
    FailFast: 'FailFast',
    ContinueOnError: 'ContinueOnError',
} as const;

export type CsvErrorPolicy =
    typeof CsvErrorPolicy[keyof typeof CsvErrorPolicy];
